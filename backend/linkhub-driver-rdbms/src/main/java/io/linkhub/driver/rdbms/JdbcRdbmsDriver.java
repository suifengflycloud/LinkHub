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
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * High-performance pooled JDBC engine for MySQL, PostgreSQL, and SQLite.
 * Features lazy HikariCP pool allocation, streaming cursor fetch bounds to prevent OOM,
 * millisecond query cancellation, EXPLAIN execution plans, and parameterized cell updates.
 */
@Component
public class JdbcRdbmsDriver implements RdbmsDriver {

    private static final Logger log = LoggerFactory.getLogger(JdbcRdbmsDriver.class);

    private final ConcurrentHashMap<String, HikariDataSource> pools = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Statement> activeStatements = new ConcurrentHashMap<>();

    @Override
    public Set<DataSourceType> supportedTypes() {
        return Set.of(DataSourceType.MYSQL, DataSourceType.POSTGRESQL, DataSourceType.SQLITE);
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
                    "Connected successfully in " + latency + "ms",
                    Map.of(
                            "driver", meta.getDriverName(),
                            "driverVersion", meta.getDriverVersion(),
                            "product", meta.getDatabaseProductName()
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
            case MYSQL -> "SHOW DATABASES";
            case POSTGRESQL -> "SELECT datname FROM pg_database WHERE datistemplate = false ORDER BY datname";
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
            throw new LinkHubException("DB_LIST_ERROR", "Failed to list databases: " + rootMessage(e), e);
        }
    }

    @Override
    public List<DatabaseObjectSummary> listTables(ResolvedEndpoint endpoint, String database, String schema) {
        DataSourceType type = endpoint.profile().type();
        List<DatabaseObjectSummary> tables = new ArrayList<>();
        try (Connection conn = getOrCreatePool(endpoint, database).getConnection()) {
            if (type == DataSourceType.SQLITE) {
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
                        Long count = null;
                        if ("TABLE".equals(objType)) {
                            count = safeCountSqlite(conn, name);
                        }
                        tables.add(new DatabaseObjectSummary(name, objType, "main", count, null));
                    }
                }
                return tables;
            }

            if (type == DataSourceType.MYSQL) {
                String dbName = (database != null && !database.isBlank()) ? database : endpoint.profile().databaseName();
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
                return tables;
            }

            if (type == DataSourceType.POSTGRESQL) {
                String targetSchema = (schema != null && !schema.isBlank()) ? schema : "public";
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
                }
                return tables;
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
            String catalog = (type == DataSourceType.MYSQL && database != null && !database.isBlank()) ? database : null;
            String schemaPattern = (type == DataSourceType.POSTGRESQL)
                    ? ((schema == null || schema.isBlank()) ? "public" : schema)
                    : null;

            Set<String> pkCols = new HashSet<>();
            try (ResultSet pkRs = meta.getPrimaryKeys(catalog, schemaPattern, tableName)) {
                while (pkRs.next()) {
                    pkCols.add(pkRs.getString("COLUMN_NAME"));
                }
            }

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
            }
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
            }

            String ddl = fetchDdl(conn, type, tableName);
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
                stmt.setMaxRows(safeMaxRows + 1); // +1 sentinel row to detect hasMoreRows cleanly
                if (endpoint.profile().type() == DataSourceType.MYSQL) {
                    stmt.setFetchSize(Math.min(500, safeMaxRows));
                } else if (endpoint.profile().type() == DataSourceType.POSTGRESQL) {
                    stmt.setFetchSize(500);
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
                    long updated = stmt.getLargeUpdateCount();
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
        String explainSql = switch (endpoint.profile().type()) {
            case MYSQL -> "EXPLAIN FORMAT=JSON " + cleanSql;
            case POSTGRESQL -> "EXPLAIN (FORMAT JSON, ANALYZE false) " + cleanSql;
            case SQLITE -> "EXPLAIN QUERY PLAN " + cleanSql;
            default -> "EXPLAIN " + cleanSql;
        };
        return executeQuery(endpoint, database, schema, explainSql, 500, executionId);
    }

    @Override
    public boolean cancelQuery(String executionId) {
        Statement stmt = activeStatements.get(executionId);
        if (stmt == null) {
            return false;
        }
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
        String q = endpoint.profile().type() == DataSourceType.MYSQL ? "`" : "\"";
        StringBuilder sql = new StringBuilder("UPDATE ")
                .append(quoteIdent(tableName, q))
                .append(" SET ")
                .append(quoteIdent(columnName, q))
                .append(" = ? WHERE ");

        List<Object> params = new ArrayList<>();
        params.add(newValue);
        int i = 0;
        for (Map.Entry<String, Object> pk : primaryKeyValues.entrySet()) {
            if (i++ > 0) sql.append(" AND ");
            if (pk.getValue() == null) {
                sql.append(quoteIdent(pk.getKey(), q)).append(" IS NULL");
            } else {
                sql.append(quoteIdent(pk.getKey(), q)).append(" = ?");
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

        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName("linkhub-" + p.type().name().toLowerCase() + "-" + p.id().substring(0, Math.min(8, p.id().length())));
        cfg.setMaximumPoolSize(p.type() == DataSourceType.SQLITE ? 2 : maxPoolSize);
        cfg.setMinimumIdle(1);
        cfg.setConnectionTimeout(10_000);
        cfg.setIdleTimeout(180_000);
        cfg.setMaxLifetime(600_000);

        String url;
        switch (p.type()) {
            case MYSQL -> {
                String ssl = p.sslEnabled() ? "REQUIRED" : "PREFERRED";
                url = String.format("jdbc:mysql://%s:%d/%s?useUnicode=true&characterEncoding=UTF-8&sslMode=%s&allowPublicKeyRetrieval=true&serverTimezone=UTC",
                        endpoint.effectiveHost(), endpoint.effectivePort(), db == null ? "" : db, ssl);
                cfg.setUsername(p.username());
                cfg.setPassword(endpoint.secrets().password());
            }
            case POSTGRESQL -> {
                String dbPart = (db == null || db.isBlank()) ? "postgres" : db;
                String sslParam = p.sslEnabled() ? "?sslmode=require" : "";
                url = String.format("jdbc:postgresql://%s:%d/%s%s",
                        endpoint.effectiveHost(), endpoint.effectivePort(), dbPart, sslParam);
                cfg.setUsername(p.username());
                cfg.setPassword(endpoint.secrets().password());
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

    private String fetchDdl(Connection conn, DataSourceType type, String tableName) {
        try {
            if (type == DataSourceType.SQLITE) {
                try (PreparedStatement ps = conn.prepareStatement("SELECT sql FROM sqlite_master WHERE name = ?")) {
                    ps.setString(1, tableName);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) return rs.getString(1);
                    }
                }
            } else if (type == DataSourceType.MYSQL) {
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SHOW CREATE TABLE `" + tableName.replace("`", "``") + "`")) {
                    if (rs.next()) return rs.getString(2);
                }
            }
        } catch (Exception ignored) {
            // Fall back to synthesized DDL preview
        }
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

    private String quoteIdent(String ident, String quote) {
        if (ident == null || ident.isBlank()) {
            throw new LinkHubException("INVALID_IDENTIFIER", "Identifier cannot be empty");
        }
        return quote + ident.replace(quote, quote + quote) + quote;
    }

    private String rootMessage(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getMessage() != null ? cur.getMessage() : cur.getClass().getSimpleName();
    }
}
