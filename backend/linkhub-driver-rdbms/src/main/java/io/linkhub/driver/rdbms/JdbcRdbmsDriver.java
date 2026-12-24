package io.linkhub.driver.rdbms;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.model.ConnectionProfile;
import io.linkhub.common.model.ConnectionTestResult;
import io.linkhub.common.model.DatabaseObjectSummary;
import io.linkhub.common.model.QueryResult;
import io.linkhub.common.model.TableDetails;
import io.linkhub.spi.RdbmsDriver;
import io.linkhub.spi.ResolvedEndpoint;
import jakarta.annotation.PreDestroy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Unified high-performance pooled JDBC engine covering 10 relational databases:
 * MySQL, PostgreSQL, SQLite, Oracle, SQL Server, ClickHouse,
 * Dameng DM, OceanBase (MySQL & Oracle modes), TiDB, and KingbaseES.
 */
@Component
public class JdbcRdbmsDriver implements RdbmsDriver {

    private static final Logger log = LoggerFactory.getLogger(JdbcRdbmsDriver.class);

    private static final Set<DataSourceType> SUPPORTED = Set.of(
            DataSourceType.MYSQL,
            DataSourceType.POSTGRESQL,
            DataSourceType.SQLITE,
            DataSourceType.ORACLE,
            DataSourceType.SQLSERVER,
            DataSourceType.CLICKHOUSE,
            DataSourceType.DAMENG,
            DataSourceType.OCEANBASE,
            DataSourceType.TIDB,
            DataSourceType.KINGBASE
    );

    private final ConcurrentHashMap<String, HikariDataSource> pools = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Statement> activeStatements = new ConcurrentHashMap<>();

    @Override
    public Set<DataSourceType> supportedTypes() {
        return SUPPORTED;
    }

    @Override
    public ConnectionTestResult testConnection(ResolvedEndpoint endpoint) {
        long start = System.currentTimeMillis();
        try (HikariDataSource ds = createDataSource(endpoint, null, 1);
             Connection conn = ds.getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            long latency = System.currentTimeMillis() - start;
            String version = meta.getDatabaseProductName() + " " + meta.getDatabaseProductVersion();
            return new ConnectionTestResult(
                    true,
                    latency,
                    version,
                    null,
                    "Connected to " + endpoint.profile().type().getDisplayName() + " in " + latency + "ms",
                    Map.of(
                            "driver", nonNull(meta.getDriverName()),
                            "driverVersion", nonNull(meta.getDriverVersion()),
                            "product", nonNull(meta.getDatabaseProductName())
                    )
            );
        } catch (Exception e) {
            long latency = System.currentTimeMillis() - start;
            return new ConnectionTestResult(false, latency, null, null, rootMessage(e), Map.of());
        }
    }

    @Override
    public List<String> listDatabases(ResolvedEndpoint endpoint) {
        DataSourceType type = endpoint.profile().type();
        if (type == DataSourceType.SQLITE) {
            return List.of(endpoint.profile().databaseName().isBlank() ? "main" : endpoint.profile().databaseName());
        }

        String sql = switch (type) {
            case MYSQL, TIDB, CLICKHOUSE -> "SHOW DATABASES";
            case OCEANBASE -> isOracleTenantMode(endpoint.profile())
                    ? "SELECT USERNAME FROM ALL_USERS ORDER BY USERNAME"
                    : "SHOW DATABASES";
            case POSTGRESQL -> "SELECT datname FROM pg_database WHERE datistemplate = false ORDER BY datname";
            case KINGBASE -> "SELECT datname FROM sys_database WHERE datistemplate = false ORDER BY datname";
            case ORACLE -> "SELECT USERNAME FROM ALL_USERS ORDER BY USERNAME";
            case DAMENG -> "SELECT DISTINCT OBJECT_NAME FROM ALL_OBJECTS WHERE OBJECT_TYPE = 'SCH' ORDER BY OBJECT_NAME";
            case SQLSERVER -> "SELECT name FROM sys.databases WHERE state_desc = 'ONLINE' ORDER BY name";
            default -> throw new LinkHubException("UNSUPPORTED_TYPE", "Unsupported RDBMS type: " + type);
        };

        List<String> dbs = new ArrayList<>();
        try (Connection conn = getOrCreatePool(endpoint, null).getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                dbs.add(rs.getString(1));
            }
            return dbs;
        } catch (SQLException e) {
            // Fallback to JDBC DatabaseMetaData catalogs/schemas for restricted privileges or Kingbase PG mode
            try (Connection conn = getOrCreatePool(endpoint, null).getConnection()) {
                DatabaseMetaData meta = conn.getMetaData();
                try (ResultSet rs = (type == DataSourceType.ORACLE || type == DataSourceType.DAMENG)
                        ? meta.getSchemas() : meta.getCatalogs()) {
                    while (rs.next()) {
                        dbs.add(rs.getString(1));
                    }
                }
                if (!dbs.isEmpty()) return dbs;
            } catch (Exception ignored) {}
            throw new LinkHubException("DB_LIST_ERROR", "Failed to list databases: " + rootMessage(e), e);
        }
    }

    @Override
    public List<DatabaseObjectSummary> listTables(ResolvedEndpoint endpoint, String database, String schema) {
        DataSourceType type = endpoint.profile().type();
        List<DatabaseObjectSummary> tables = new ArrayList<>();
        try (Connection conn = getOrCreatePool(endpoint, database).getConnection()) {
            switch (type) {
                case SQLITE -> listSqliteTables(conn, tables);
                case MYSQL, TIDB -> listMysqlLikeTables(conn, endpoint, database, tables);
                case OCEANBASE -> {
                    if (isOracleTenantMode(endpoint.profile())) {
                        listOracleLikeTables(conn, endpoint, database, schema, tables);
                    } else {
                        listMysqlLikeTables(conn, endpoint, database, tables);
                    }
                }
                case POSTGRESQL, KINGBASE -> listPgLikeTables(conn, schema, tables);
                case CLICKHOUSE -> listClickHouseTables(conn, endpoint, database, tables);
                case ORACLE, DAMENG -> listOracleLikeTables(conn, endpoint, database, schema, tables);
                case SQLSERVER -> listSqlServerTables(conn, schema, tables);
                default -> listViaJdbcMetadata(conn, database, schema, tables);
            }
            return tables;
        } catch (SQLException e) {
            throw new LinkHubException("TABLE_LIST_ERROR", "Failed to list tables: " + rootMessage(e), e);
        }
    }

    @Override
    public TableDetails getTableDetails(ResolvedEndpoint endpoint, String database, String schema, String tableName) {
        DataSourceType type = endpoint.profile().type();
        try (Connection conn = getOrCreatePool(endpoint, database).getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            String catalog = (isMysqlFamily(type, endpoint.profile()) || type == DataSourceType.SQLSERVER)
                    && database != null && !database.isBlank() ? database : null;
            String schemaPattern = resolveSchemaPattern(type, endpoint.profile(), database, schema);

            Set<String> pkCols = new HashSet<>();
            try (ResultSet pkRs = meta.getPrimaryKeys(catalog, schemaPattern, tableName)) {
                while (pkRs.next()) {
                    pkCols.add(pkRs.getString("COLUMN_NAME"));
                }
            } catch (SQLException ignored) {}

            List<TableDetails.ColumnSchema> columns = new ArrayList<>();
            try (ResultSet colRs = meta.getColumns(catalog, schemaPattern, tableName, "%")) {
                while (colRs.next()) {
                    String colName = colRs.getString("COLUMN_NAME");
                    String isAuto = "";
                    try {
                        isAuto = colRs.getString("IS_AUTOINCREMENT");
                    } catch (SQLException ignored) {}
                    columns.add(new TableDetails.ColumnSchema(
                            colName,
                            colRs.getString("TYPE_NAME"),
                            colRs.getInt("COLUMN_SIZE"),
                            colRs.getInt("DECIMAL_DIGITS"),
                            colRs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls,
                            pkCols.contains(colName),
                            "YES".equalsIgnoreCase(isAuto),
                            colRs.getString("COLUMN_DEF"),
                            colRs.getString("REMARKS")
                    ));
                }
            }

            Map<String, List<String>> idxCols = new LinkedHashMap<>();
            Map<String, Boolean> idxUnique = new HashMap<>();
            try (ResultSet idxRs = meta.getIndexInfo(catalog, schemaPattern, tableName, false, true)) {
                while (idxRs.next()) {
                    String idxName = idxRs.getString("INDEX_NAME");
                    String colName = idxRs.getString("COLUMN_NAME");
                    if (idxName == null || colName == null) continue;
                    idxCols.computeIfAbsent(idxName, k -> new ArrayList<>()).add(colName);
                    idxUnique.put(idxName, !idxRs.getBoolean("NON_UNIQUE"));
                }
            } catch (SQLException ignored) {}

            List<TableDetails.IndexSchema> indexes = idxCols.entrySet().stream()
                    .map(e -> new TableDetails.IndexSchema(e.getKey(), idxUnique.getOrDefault(e.getKey(), false), e.getValue(), "BTREE"))
                    .toList();

            List<TableDetails.ForeignKeySchema> fks = new ArrayList<>();
            try (ResultSet fkRs = meta.getImportedKeys(catalog, schemaPattern, tableName)) {
                while (fkRs.next()) {
                    fks.add(new TableDetails.ForeignKeySchema(
                            fkRs.getString("FK_NAME"),
                            fkRs.getString("FKCOLUMN_NAME"),
                            fkRs.getString("PKTABLE_NAME"),
                            fkRs.getString("PKCOLUMN_NAME"),
                            String.valueOf(fkRs.getShort("UPDATE_RULE")),
                            String.valueOf(fkRs.getShort("DELETE_RULE"))
                    ));
                }
            } catch (SQLException ignored) {}

            String ddl = fetchDdl(conn, type, endpoint.profile(), schemaPattern, tableName);
            Long estRows = (type == DataSourceType.SQLITE) ? safeCountSqlite(conn, tableName) : null;

            return new TableDetails(
                    database != null ? database : endpoint.profile().databaseName(),
                    schemaPattern != null ? schemaPattern : "main",
                    tableName,
                    "TABLE",
                    null,
                    estRows,
                    columns,
                    indexes,
                    fks,
                    ddl
            );
        } catch (SQLException e) {
            throw new LinkHubException("TABLE_DETAIL_ERROR", "Failed to inspect table " + tableName + ": " + rootMessage(e), e);
        }
    }

    @Override
    public QueryResult executeQuery(
            ResolvedEndpoint endpoint,
            String database,
            String schema,
            String sql,
            int maxRows,
            String executionId
    ) {
        String execId = (executionId != null && !executionId.isBlank()) ? executionId : UUID.randomUUID().toString();
        int safeMaxRows = Math.max(1, Math.min(maxRows, 100_000));
        long startExec = System.currentTimeMillis();

        try (Connection conn = getOrCreatePool(endpoint, database).getConnection();
             Statement stmt = conn.createStatement()) {
            activeStatements.put(execId, stmt);
            try {
                try {
                    stmt.setMaxRows(safeMaxRows + 1);
                } catch (SQLException | AbstractMethodError ignored) {}

                DataSourceType type = endpoint.profile().type();
                if (type == DataSourceType.MYSQL || type == DataSourceType.TIDB || type == DataSourceType.OCEANBASE) {
                    try { stmt.setFetchSize(Math.min(500, safeMaxRows)); } catch (Exception ignored) {}
                } else if (type == DataSourceType.POSTGRESQL || type == DataSourceType.KINGBASE
                        || type == DataSourceType.ORACLE || type == DataSourceType.DAMENG) {
                    try { stmt.setFetchSize(500); } catch (Exception ignored) {}
                }

                boolean hasResultSet = stmt.execute(sql);
                long execElapsed = System.currentTimeMillis() - startExec;

                if (hasResultSet) {
                    long fetchStart = System.currentTimeMillis();
                    try (ResultSet rs = stmt.getResultSet()) {
                        ResultSetMetaData rsMeta = rs.getMetaData();
                        int colCount = rsMeta.getColumnCount();
                        List<QueryResult.ColumnInfo> columns = new ArrayList<>(colCount);
                        for (int i = 1; i <= colCount; i++) {
                            columns.add(new QueryResult.ColumnInfo(
                                    rsMeta.getColumnName(i),
                                    rsMeta.getColumnLabel(i),
                                    rsMeta.getColumnTypeName(i),
                                    rsMeta.getColumnType(i),
                                    rsMeta.isNullable(i) != ResultSetMetaData.columnNoNulls,
                                    false,
                                    false
                            ));
                        }

                        List<List<Object>> rows = new ArrayList<>();
                        boolean hasMore = false;
                        while (rs.next()) {
                            if (rows.size() >= safeMaxRows) {
                                hasMore = true;
                                break;
                            }
                            List<Object> row = new ArrayList<>(colCount);
                            for (int i = 1; i <= colCount; i++) {
                                row.add(normalizeJdbcValue(rs.getObject(i)));
                            }
                            rows.add(row);
                        }
                        long fetchElapsed = System.currentTimeMillis() - fetchStart;
                        return new QueryResult(
                                execId,
                                "SELECT",
                                columns,
                                rows,
                                rows.size(),
                                hasMore,
                                false,
                                execElapsed,
                                fetchElapsed,
                                null,
                                hasMore ? "Showing first " + safeMaxRows + " rows (more available)" : null
                        );
                    }
                } else {
                    long updated = -1;
                    try { updated = stmt.getLargeUpdateCount(); } catch (Throwable ignored) {}
                    if (updated < 0) updated = stmt.getUpdateCount();
                    return new QueryResult(
                            execId,
                            "DML",
                            List.of(),
                            List.of(),
                            Math.max(0, updated),
                            false,
                            false,
                            execElapsed,
                            0,
                            null,
                            "Query executed successfully. Affected rows: " + Math.max(0, updated)
                    );
                }
            } finally {
                activeStatements.remove(execId);
            }
        } catch (SQLException e) {
            throw new LinkHubException("SQL_EXEC_ERROR", rootMessage(e), e);
        }
    }

    @Override
    public QueryResult explainQuery(ResolvedEndpoint endpoint, String database, String schema, String sql, String executionId) {
        String cleanSql = sql.trim();
        if (cleanSql.endsWith(";")) {
            cleanSql = cleanSql.substring(0, cleanSql.length() - 1);
        }
        DataSourceType type = endpoint.profile().type();
        String explainSql = switch (type) {
            case MYSQL -> "EXPLAIN FORMAT=JSON " + cleanSql;
            case TIDB -> "EXPLAIN FORMAT='verbose' " + cleanSql;
            case OCEANBASE -> isOracleTenantMode(endpoint.profile())
                    ? "EXPLAIN PLAN FOR " + cleanSql
                    : "EXPLAIN FORMAT=JSON " + cleanSql;
            case POSTGRESQL, KINGBASE -> "EXPLAIN (FORMAT JSON, ANALYZE false) " + cleanSql;
            case SQLITE -> "EXPLAIN QUERY PLAN " + cleanSql;
            case CLICKHOUSE -> "EXPLAIN PLAN " + cleanSql;
            case DAMENG -> "EXPLAIN " + cleanSql;
            case ORACLE -> "EXPLAIN PLAN FOR " + cleanSql;
            case SQLSERVER -> "SET SHOWPLAN_TEXT ON; " + cleanSql;
            default -> "EXPLAIN " + cleanSql;
        };
        return executeQuery(endpoint, database, schema, explainSql, 500, executionId);
    }

    @Override
    public boolean cancelQuery(String executionId) {
        Statement stmt = activeStatements.get(executionId);
        if (stmt == null) return false;
        try {
            stmt.cancel();
            return true;
        } catch (SQLException e) {
            log.warn("Failed to cancel query {}: {}", executionId, e.getMessage());
            return false;
        }
    }

    @Override
    public int updateCell(
            ResolvedEndpoint endpoint,
            String database,
            String schema,
            String tableName,
            String columnName,
            Object newValue,
            Map<String, Object> primaryKeyValues
    ) {
        if (primaryKeyValues == null || primaryKeyValues.isEmpty()) {
            throw new LinkHubException("MISSING_PRIMARY_KEY", "Inline cell update requires primary key values");
        }
        DataSourceType type = endpoint.profile().type();
        StringBuilder sql = new StringBuilder("UPDATE ")
                .append(quoteIdent(tableName, type, endpoint.profile()))
                .append(" SET ")
                .append(quoteIdent(columnName, type, endpoint.profile()))
                .append(" = ? WHERE ");

        List<Object> params = new ArrayList<>();
        params.add(newValue);
        int i = 0;
        for (Map.Entry<String, Object> pk : primaryKeyValues.entrySet()) {
            if (i++ > 0) sql.append(" AND ");
            if (pk.getValue() == null) {
                sql.append(quoteIdent(pk.getKey(), type, endpoint.profile())).append(" IS NULL");
            } else {
                sql.append(quoteIdent(pk.getKey(), type, endpoint.profile())).append(" = ?");
                params.add(pk.getValue());
            }
        }

        try (Connection conn = getOrCreatePool(endpoint, database).getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            for (int p = 0; p < params.size(); p++) {
                ps.setObject(p + 1, params.get(p));
            }
            return ps.executeUpdate();
        } catch (SQLException e) {
            throw new LinkHubException("CELL_UPDATE_ERROR", "Failed to update cell: " + rootMessage(e), e);
        }
    }

    @Override
    public int insertBatch(
            ResolvedEndpoint endpoint,
            String database,
            String schema,
            String tableName,
            List<String> columns,
            List<List<Object>> rows
    ) {
        if (columns == null || columns.isEmpty() || rows == null || rows.isEmpty()) {
            return 0;
        }
        DataSourceType type = endpoint.profile().type();
        ConnectionProfile profile = endpoint.profile();
        String colList = columns.stream()
                .map(c -> quoteIdent(c, type, profile))
                .collect(java.util.stream.Collectors.joining(", "));
        String placeholders = columns.stream().map(c -> "?").collect(java.util.stream.Collectors.joining(", "));
        String sql = "INSERT INTO " + quoteIdent(tableName, type, profile)
                + " (" + colList + ") VALUES (" + placeholders + ")";

        try (Connection conn = getOrCreatePool(endpoint, database).getConnection()) {
            boolean originalAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            int inserted = 0;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                int batchCount = 0;
                for (List<Object> row : rows) {
                    for (int i = 0; i < columns.size(); i++) {
                        Object val = i < row.size() ? row.get(i) : null;
                        ps.setObject(i + 1, val);
                    }
                    ps.addBatch();
                    batchCount++;
                    if (batchCount >= 500) {
                        int[] counts = ps.executeBatch();
                        for (int c : counts) inserted += (c >= 0 ? c : 1);
                        batchCount = 0;
                    }
                }
                if (batchCount > 0) {
                    int[] counts = ps.executeBatch();
                    for (int c : counts) inserted += (c >= 0 ? c : 1);
                }
                conn.commit();
                return inserted;
            } catch (Exception e) {
                try { conn.rollback(); } catch (SQLException ignored) {}
                throw new LinkHubException("BATCH_IMPORT_ERROR", "Batch insert rolled back: " + rootMessage(e), e);
            } finally {
                try { conn.setAutoCommit(originalAutoCommit); } catch (SQLException ignored) {}
            }
        } catch (LinkHubException e) {
            throw e;
        } catch (SQLException e) {
            throw new LinkHubException("BATCH_IMPORT_ERROR", "Failed to open connection for import: " + rootMessage(e), e);
        }
    }

    @Override
    public void closeConnection(String connectionId) {
        pools.entrySet().removeIf(entry -> {
            if (entry.getKey().startsWith(connectionId + "::")) {
                entry.getValue().close();
                return true;
            }
            return false;
        });
    }

    @PreDestroy
    public void shutdown() {
        pools.values().forEach(HikariDataSource::close);
        pools.clear();
    }

    private HikariDataSource getOrCreatePool(ResolvedEndpoint endpoint, String databaseOverride) {
        String dbKey = (databaseOverride != null && !databaseOverride.isBlank())
                ? databaseOverride
                : endpoint.profile().databaseName();
        String poolKey = endpoint.profile().id() + "::" + endpoint.effectiveHost() + ":" + endpoint.effectivePort() + "::" + dbKey;
        return pools.computeIfAbsent(poolKey, k -> createDataSource(endpoint, databaseOverride, 5));
    }

    private HikariDataSource createDataSource(ResolvedEndpoint endpoint, String databaseOverride, int maxPoolSize) {
        ConnectionProfile p = endpoint.profile();
        String db = (databaseOverride != null && !databaseOverride.isBlank()) ? databaseOverride : p.databaseName();
        String host = endpoint.effectiveHost();
        int port = endpoint.effectivePort() > 0 ? endpoint.effectivePort() : p.type().getDefaultPort();

        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName("linkhub-" + p.type().name().toLowerCase(Locale.ROOT) + "-" + p.id().substring(0, Math.min(8, p.id().length())));
        cfg.setMaximumPoolSize(p.type() == DataSourceType.SQLITE ? 2 : maxPoolSize);
        cfg.setMinimumIdle(0);
        cfg.setConnectionTimeout(12_000);
        cfg.setIdleTimeout(180_000);
        cfg.setMaxLifetime(600_000);

        String safeDb = p.type() == DataSourceType.SQLITE ? nonNull(db) : sanitizeJdbcDbName(db);
        String url;
        switch (p.type()) {
            case MYSQL -> {
                String ssl = p.sslEnabled() ? "REQUIRED" : "PREFERRED";
                url = String.format("jdbc:mysql://%s:%d/%s?useUnicode=true&characterEncoding=UTF-8&sslMode=%s&allowPublicKeyRetrieval=true&serverTimezone=UTC",
                        host, port, safeDb, ssl);
                setCredentials(cfg, p.username(), endpoint.secrets().password());
            }
            case TIDB -> {
                String ssl = p.sslEnabled() ? "VERIFY_IDENTITY" : "PREFERRED";
                url = String.format("jdbc:mysql://%s:%d/%s?useUnicode=true&characterEncoding=UTF-8&sslMode=%s&allowPublicKeyRetrieval=true&serverTimezone=UTC&enabledTLSProtocols=TLSv1.2,TLSv1.3",
                        host, port, safeDb, ssl);
                setCredentials(cfg, p.username(), endpoint.secrets().password());
            }
            case OCEANBASE -> {
                cfg.setDriverClassName("com.oceanbase.jdbc.Driver");
                String sslParam = p.sslEnabled() ? "&useSSL=true" : "&useSSL=false";
                url = String.format("jdbc:oceanbase://%s:%d/%s?useUnicode=true&characterEncoding=UTF-8%s",
                        host, port, safeDb, sslParam);
                setCredentials(cfg, p.username(), endpoint.secrets().password());
            }
            case POSTGRESQL -> {
                String dbPart = isBlank(safeDb) ? "postgres" : safeDb;
                String sslParam = p.sslEnabled() ? "?sslmode=require" : "";
                url = String.format("jdbc:postgresql://%s:%d/%s%s", host, port, dbPart, sslParam);
                setCredentials(cfg, p.username(), endpoint.secrets().password());
            }
            case KINGBASE -> {
                cfg.setDriverClassName("com.kingbase8.Driver");
                String dbPart = isBlank(safeDb) ? "test" : safeDb;
                String sslParam = p.sslEnabled() ? "?ssl=true&sslmode=require" : "";
                url = String.format("jdbc:kingbase8://%s:%d/%s%s", host, port, dbPart, sslParam);
                setCredentials(cfg, p.username(), endpoint.secrets().password());
            }
            case ORACLE -> {
                cfg.setDriverClassName("oracle.jdbc.OracleDriver");
                String serviceOrSid = isBlank(safeDb) ? "ORCL" : safeDb;
                boolean sidMode = "SID".equalsIgnoreCase(option(p, "oracleMode"));
                url = sidMode
                        ? String.format("jdbc:oracle:thin:@%s:%d:%s", host, port, serviceOrSid)
                        : String.format("jdbc:oracle:thin:@//%s:%d/%s", host, port, serviceOrSid);
                setCredentials(cfg, p.username(), endpoint.secrets().password());
            }
            case SQLSERVER -> {
                cfg.setDriverClassName("com.microsoft.sqlserver.jdbc.SQLServerDriver");
                String dbParam = isBlank(safeDb) ? "" : ";databaseName=" + safeDb;
                String encrypt = p.sslEnabled() ? "true;trustServerCertificate=false" : "false;trustServerCertificate=true";
                url = String.format("jdbc:sqlserver://%s:%d%s;encrypt=%s", host, port, dbParam, encrypt);
                setCredentials(cfg, p.username(), endpoint.secrets().password());
            }
            case CLICKHOUSE -> {
                cfg.setDriverClassName("com.clickhouse.jdbc.ClickHouseDriver");
                String scheme = p.sslEnabled() ? "https" : "http";
                String dbPart = isBlank(safeDb) ? "default" : safeDb;
                url = String.format("jdbc:clickhouse:%s://%s:%d/%s", scheme, host, port, dbPart);
                setCredentials(cfg, p.username(), endpoint.secrets().password());
            }
            case DAMENG -> {
                cfg.setDriverClassName("dm.jdbc.driver.DmDriver");
                String schemaParam = isBlank(safeDb) ? "" : "?schema=" + safeDb;
                url = String.format("jdbc:dm://%s:%d%s", host, port, schemaParam);
                setCredentials(cfg, p.username(), endpoint.secrets().password());
            }
            case SQLITE -> {
                String filePath = !p.host().isBlank() ? p.host() : db;
                url = "jdbc:sqlite:" + filePath;
            }
            default -> throw new LinkHubException("UNSUPPORTED_TYPE", "Unsupported JDBC driver type: " + p.type());
        }

        cfg.setJdbcUrl(url);
        return new HikariDataSource(cfg);
    }

    private String sanitizeJdbcDbName(String raw) {
        if (raw == null || raw.isBlank()) return "";
        String trimmed = raw.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '?' || c == '&' || c == ';' || c == '#' || c == '\r' || c == '\n' || c == '\0') {
                throw new LinkHubException("INVALID_DATABASE_NAME",
                        "Database name contains disallowed JDBC URL control character: '" + c + "'");
            }
        }
        return trimmed;
    }

    private void listSqliteTables(Connection conn, List<DatabaseObjectSummary> tables) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("""
                     SELECT name, UPPER(type) AS obj_type
                     FROM sqlite_master
                     WHERE type IN ('table', 'view') AND name NOT LIKE 'sqlite_%'
                     ORDER BY type ASC, name ASC
                     """)) {
            while (rs.next()) {
                String name = rs.getString("name");
                String objType = rs.getString("obj_type");
                Long count = "TABLE".equals(objType) ? safeCountSqlite(conn, name) : null;
                tables.add(new DatabaseObjectSummary(name, objType, "main", count, null));
            }
        }
    }

    private void listMysqlLikeTables(Connection conn, ResolvedEndpoint endpoint, String database, List<DatabaseObjectSummary> tables)
            throws SQLException {
        String dbName = !isBlank(database) ? database : endpoint.profile().databaseName();
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT TABLE_NAME, TABLE_TYPE, TABLE_ROWS, TABLE_COMMENT
                FROM information_schema.TABLES
                WHERE TABLE_SCHEMA = ?
                ORDER BY TABLE_TYPE ASC, TABLE_NAME ASC
                """)) {
            ps.setString(1, dbName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String rawType = rs.getString("TABLE_TYPE");
                    String objType = rawType != null && rawType.contains("VIEW") ? "VIEW" : "TABLE";
                    long rows = rs.getLong("TABLE_ROWS");
                    tables.add(new DatabaseObjectSummary(
                            rs.getString("TABLE_NAME"),
                            objType,
                            dbName,
                            rs.wasNull() ? null : rows,
                            rs.getString("TABLE_COMMENT")
                    ));
                }
            }
        }
    }

    private void listPgLikeTables(Connection conn, String schema, List<DatabaseObjectSummary> tables) throws SQLException {
        String targetSchema = !isBlank(schema) ? schema : "public";
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT c.relname AS table_name,
                       CASE c.relkind WHEN 'v' THEN 'VIEW' WHEN 'm' THEN 'MATVIEW' ELSE 'TABLE' END AS obj_type,
                       GREATEST(c.reltuples::bigint, 0) AS est_rows,
                       obj_description(c.oid, 'pg_class') AS comment
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = ? AND c.relkind IN ('r', 'p', 'v', 'm')
                ORDER BY obj_type ASC, c.relname ASC
                """)) {
            ps.setString(1, targetSchema);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    tables.add(new DatabaseObjectSummary(
                            rs.getString("table_name"),
                            rs.getString("obj_type"),
                            targetSchema,
                            rs.getLong("est_rows"),
                            rs.getString("comment")
                    ));
                }
            }
        } catch (SQLException e) {
            listViaJdbcMetadata(conn, null, targetSchema, tables);
        }
    }

    private void listClickHouseTables(Connection conn, ResolvedEndpoint endpoint, String database, List<DatabaseObjectSummary> tables)
            throws SQLException {
        String dbName = !isBlank(database) ? database : (isBlank(endpoint.profile().databaseName()) ? "default" : endpoint.profile().databaseName());
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT name, engine, total_rows, comment
                FROM system.tables
                WHERE database = ?
                ORDER BY name ASC
                """)) {
            ps.setString(1, dbName);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String engine = nonNull(rs.getString("engine"));
                    String objType = engine.toUpperCase(Locale.ROOT).contains("VIEW") ? "VIEW" : "TABLE";
                    long rows = rs.getLong("total_rows");
                    tables.add(new DatabaseObjectSummary(
                            rs.getString("name"),
                            objType,
                            dbName,
                            rs.wasNull() ? null : rows,
                            rs.getString("comment")
                    ));
                }
            }
        }
    }

    private void listOracleLikeTables(Connection conn, ResolvedEndpoint endpoint, String database, String schema,
                                      List<DatabaseObjectSummary> tables) throws SQLException {
        String owner = !isBlank(schema) ? schema : (!isBlank(database) ? database : endpoint.profile().username());
        String upperOwner = nonNull(owner).toUpperCase(Locale.ROOT);
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT TABLE_NAME, 'TABLE' AS OBJ_TYPE, NUM_ROWS
                FROM ALL_TABLES
                WHERE OWNER = ?
                UNION ALL
                SELECT VIEW_NAME, 'VIEW' AS OBJ_TYPE, NULL
                FROM ALL_VIEWS
                WHERE OWNER = ?
                ORDER BY 2 ASC, 1 ASC
                """)) {
            ps.setString(1, upperOwner);
            ps.setString(2, upperOwner);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long rows = rs.getLong(3);
                    tables.add(new DatabaseObjectSummary(
                            rs.getString(1),
                            rs.getString(2),
                            upperOwner,
                            rs.wasNull() ? null : rows,
                            null
                    ));
                }
            }
        } catch (SQLException e) {
            listViaJdbcMetadata(conn, null, upperOwner, tables);
        }
    }

    private void listSqlServerTables(Connection conn, String schema, List<DatabaseObjectSummary> tables) throws SQLException {
        String targetSchema = !isBlank(schema) ? schema : "dbo";
        try (PreparedStatement ps = conn.prepareStatement("""
                SELECT TABLE_NAME, TABLE_TYPE, TABLE_SCHEMA
                FROM INFORMATION_SCHEMA.TABLES
                WHERE TABLE_SCHEMA = ?
                ORDER BY TABLE_TYPE ASC, TABLE_NAME ASC
                """)) {
            ps.setString(1, targetSchema);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String rawType = nonNull(rs.getString("TABLE_TYPE"));
                    tables.add(new DatabaseObjectSummary(
                            rs.getString("TABLE_NAME"),
                            rawType.contains("VIEW") ? "VIEW" : "TABLE",
                            rs.getString("TABLE_SCHEMA"),
                            null,
                            null
                    ));
                }
            }
        }
    }

    private void listViaJdbcMetadata(Connection conn, String database, String schema, List<DatabaseObjectSummary> tables)
            throws SQLException {
        DatabaseMetaData meta = conn.getMetaData();
        try (ResultSet rs = meta.getTables(database, schema, "%", new String[]{"TABLE", "VIEW"})) {
            while (rs.next()) {
                tables.add(new DatabaseObjectSummary(
                        rs.getString("TABLE_NAME"),
                        rs.getString("TABLE_TYPE"),
                        rs.getString("TABLE_SCHEM"),
                        null,
                        rs.getString("REMARKS")
                ));
            }
        }
    }

    private String fetchDdl(Connection conn, DataSourceType type, ConnectionProfile profile, String schema, String tableName) {
        try {
            if (type == DataSourceType.SQLITE) {
                try (PreparedStatement ps = conn.prepareStatement("SELECT sql FROM sqlite_master WHERE name = ?")) {
                    ps.setString(1, tableName);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) return rs.getString(1);
                    }
                }
            } else if (isMysqlFamily(type, profile) || type == DataSourceType.CLICKHOUSE) {
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SHOW CREATE TABLE `" + tableName.replace("`", "``") + "`")) {
                    if (rs.next()) return rs.getMetaData().getColumnCount() >= 2 ? rs.getString(2) : rs.getString(1);
                }
            } else if (type == DataSourceType.ORACLE) {
                try (PreparedStatement ps = conn.prepareStatement("SELECT DBMS_METADATA.GET_DDL('TABLE', ?, ?) FROM DUAL")) {
                    ps.setString(1, tableName.toUpperCase(Locale.ROOT));
                    ps.setString(2, nonNull(schema).toUpperCase(Locale.ROOT));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) return rs.getString(1);
                    }
                }
            } else if (type == DataSourceType.DAMENG) {
                try (PreparedStatement ps = conn.prepareStatement("SELECT DBMS_METADATA.GET_DDL('TABLE', ?, ?) FROM DUAL")) {
                    ps.setString(1, tableName);
                    ps.setString(2, schema);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) return rs.getString(1);
                    }
                }
            }
        } catch (Exception ignored) {}
        return "-- DDL preview for " + tableName;
    }

    private Long safeCountSqlite(Connection conn, String tableName) {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM \"" + tableName.replace("\"", "\"\"") + "\"")) {
            return rs.next() ? rs.getLong(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String resolveSchemaPattern(DataSourceType type, ConnectionProfile p, String database, String schema) {
        return switch (type) {
            case POSTGRESQL, KINGBASE -> isBlank(schema) ? "public" : schema;
            case SQLSERVER -> isBlank(schema) ? "dbo" : schema;
            case ORACLE, DAMENG -> (!isBlank(schema) ? schema : (!isBlank(database) ? database : p.username())).toUpperCase(Locale.ROOT);
            case OCEANBASE -> isOracleTenantMode(p) ? (!isBlank(schema) ? schema : p.username()).toUpperCase(Locale.ROOT) : null;
            default -> null;
        };
    }

    private boolean isMysqlFamily(DataSourceType type, ConnectionProfile p) {
        return type == DataSourceType.MYSQL || type == DataSourceType.TIDB
                || (type == DataSourceType.OCEANBASE && !isOracleTenantMode(p));
    }

    private boolean isOracleTenantMode(ConnectionProfile p) {
        return "ORACLE".equalsIgnoreCase(option(p, "tenantMode"));
    }

    private String option(ConnectionProfile p, String key) {
        return (p.extraOptions() == null) ? "" : nonNull(p.extraOptions().get(key));
    }

    private void setCredentials(HikariConfig cfg, String username, String password) {
        if (!isBlank(username)) cfg.setUsername(username);
        if (password != null && !password.isEmpty()) cfg.setPassword(password);
    }

    private Object normalizeJdbcValue(Object value) {
        if (value == null) return null;
        if (value instanceof byte[] bytes) {
            return "0x" + Base64.getEncoder().encodeToString(bytes);
        }
        if (value instanceof Number || value instanceof Boolean || value instanceof String) {
            return value;
        }
        return value.toString();
    }

    private String quoteIdent(String ident, DataSourceType type, ConnectionProfile profile) {
        if (isBlank(ident)) throw new LinkHubException("INVALID_IDENTIFIER", "Identifier cannot be empty");
        if (type == DataSourceType.SQLSERVER) {
            return "[" + ident.replace("]", "]]") + "]";
        }
        String q = isMysqlFamily(type, profile) || type == DataSourceType.CLICKHOUSE ? "`" : "\"";
        return q + ident.replace(q, q + q) + q;
    }

    private String rootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getMessage() != null ? cur.getMessage() : cur.getClass().getSimpleName();
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private String nonNull(String s) {
        return s == null ? "" : s;
    }
}
