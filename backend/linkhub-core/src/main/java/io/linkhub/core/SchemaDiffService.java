package io.linkhub.core;

import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.model.DatabaseObjectSummary;
import io.linkhub.common.model.SchemaDiffReport;
import io.linkhub.common.model.TableDetails;
import io.linkhub.spi.RdbmsDriver;
import io.linkhub.spi.ResolvedEndpoint;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * Compares schemas across any two RDBMS connections/databases (e.g. DEV -> PROD)
 * and synthesizes safe, reviewable CREATE/ALTER migration SQL scripts.
 */
@Service
public class SchemaDiffService {

    private static final int MAX_DIFF_TABLES = 200;

    private final EndpointResolver endpointResolver;
    private final DriverRegistry driverRegistry;

    public SchemaDiffService(EndpointResolver endpointResolver, DriverRegistry driverRegistry) {
        this.endpointResolver = endpointResolver;
        this.driverRegistry = driverRegistry;
    }

    public SchemaDiffReport compare(
            String sourceConnId, String sourceDb, String sourceSchema,
            String targetConnId, String targetDb, String targetSchema
    ) {
        ResolvedEndpoint srcEp = endpointResolver.resolveById(sourceConnId);
        ResolvedEndpoint tgtEp = endpointResolver.resolveById(targetConnId);
        DataSourceType targetType = tgtEp.profile().type();

        Map<String, TableDetails> srcTables = loadSchemaMap(srcEp, sourceDb, sourceSchema);
        Map<String, TableDetails> tgtTables = loadSchemaMap(tgtEp, targetDb, targetSchema);

        Set<String> allTableNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        allTableNames.addAll(srcTables.keySet());
        allTableNames.addAll(tgtTables.keySet());

        int added = 0, removed = 0, modified = 0, identical = 0;
        List<SchemaDiffReport.TableDiff> tableDiffs = new ArrayList<>();
        StringBuilder fullSql = new StringBuilder();
        fullSql.append("-- LinkHub Schema Migration Plan\n");
        fullSql.append("-- Source: ").append(srcEp.profile().name()).append(" (").append(safe(sourceDb)).append(")\n");
        fullSql.append("-- Target: ").append(tgtEp.profile().name()).append(" (").append(safe(targetDb)).append(")\n\n");

        for (String tableName : allTableNames) {
            TableDetails src = srcTables.get(tableName);
            TableDetails tgt = tgtTables.get(tableName);
            String displayName = src != null ? src.tableName() : tgt.tableName();
            String qTable = quoteIdent(displayName, targetType);

            if (src != null && tgt == null) {
                added++;
                String ddl = (src.ddl() != null && !src.ddl().isBlank() && !src.ddl().startsWith("--"))
                        ? ensureSemicolon(src.ddl())
                        : synthesizeCreateTable(src, targetType);
                tableDiffs.add(new SchemaDiffReport.TableDiff(
                        displayName, "ADDED", List.of(), List.of(), ddl
                ));
                fullSql.append("-- [ADDED TABLE] ").append(displayName).append("\n").append(ddl).append("\n\n");
            } else if (src == null && tgt != null) {
                removed++;
                String dropSql = "-- Review carefully before uncommenting destructive drop:\n-- DROP TABLE " + qTable + ";";
                tableDiffs.add(new SchemaDiffReport.TableDiff(
                        displayName, "REMOVED", List.of(), List.of(), dropSql
                ));
                fullSql.append("-- [REMOVED TABLE] ").append(displayName).append("\n").append(dropSql).append("\n\n");
            } else if (src != null) {
                List<SchemaDiffReport.ColumnDiff> colDiffs = new ArrayList<>();
                List<String> idxChanges = new ArrayList<>();
                StringBuilder tblSql = new StringBuilder();

                Map<String, TableDetails.ColumnSchema> srcCols = src.columns().stream()
                        .collect(Collectors.toMap(c -> c.name().toLowerCase(), c -> c, (a, b) -> a, LinkedHashMap::new));
                Map<String, TableDetails.ColumnSchema> tgtCols = tgt.columns().stream()
                        .collect(Collectors.toMap(c -> c.name().toLowerCase(), c -> c, (a, b) -> a, LinkedHashMap::new));

                for (var entry : srcCols.entrySet()) {
                    TableDetails.ColumnSchema sc = entry.getValue();
                    TableDetails.ColumnSchema tc = tgtCols.get(entry.getKey());
                    String qCol = quoteIdent(sc.name(), targetType);
                    if (tc == null) {
                        colDiffs.add(new SchemaDiffReport.ColumnDiff(sc.name(), "ADDED", formatCol(sc), null));
                        tblSql.append("ALTER TABLE ").append(qTable).append(" ADD COLUMN ")
                                .append(qCol).append(" ").append(formatCol(sc)).append(";\n");
                    } else if (!formatCol(sc).equalsIgnoreCase(formatCol(tc))) {
                        colDiffs.add(new SchemaDiffReport.ColumnDiff(sc.name(), "MODIFIED", formatCol(sc), formatCol(tc)));
                        tblSql.append("-- Column modified: ").append(sc.name())
                                .append(" (").append(formatCol(tc)).append(" -> ").append(formatCol(sc)).append(")\n")
                                .append("ALTER TABLE ").append(qTable).append(" ALTER COLUMN ")
                                .append(qCol).append(" TYPE ").append(sc.typeName()).append(";\n");
                    }
                }

                for (var entry : tgtCols.entrySet()) {
                    if (!srcCols.containsKey(entry.getKey())) {
                        TableDetails.ColumnSchema tc = entry.getValue();
                        colDiffs.add(new SchemaDiffReport.ColumnDiff(tc.name(), "REMOVED", null, formatCol(tc)));
                        tblSql.append("-- Review before dropping column:\n-- ALTER TABLE ").append(qTable)
                                .append(" DROP COLUMN ").append(quoteIdent(tc.name(), targetType)).append(";\n");
                    }
                }

                Set<String> tgtIdxNames = tgt.indexes().stream()
                        .map(i -> i.name().toLowerCase()).collect(Collectors.toSet());
                for (TableDetails.IndexSchema idx : src.indexes()) {
                    if (!tgtIdxNames.contains(idx.name().toLowerCase())) {
                        String cols = idx.columns().stream()
                                .map(c -> quoteIdent(c, targetType))
                                .collect(Collectors.joining(", "));
                        String createIdx = "CREATE " + (idx.unique() ? "UNIQUE " : "") + "INDEX "
                                + quoteIdent(idx.name(), targetType)
                                + " ON " + qTable + " (" + cols + ");";
                        idxChanges.add("+ INDEX " + idx.name() + " (" + String.join(", ", idx.columns()) + ")");
                        tblSql.append(createIdx).append("\n");
                    }
                }

                if (colDiffs.isEmpty() && idxChanges.isEmpty()) {
                    identical++;
                    tableDiffs.add(new SchemaDiffReport.TableDiff(displayName, "IDENTICAL", List.of(), List.of(), ""));
                } else {
                    modified++;
                    String sqlBlock = tblSql.toString().trim();
                    tableDiffs.add(new SchemaDiffReport.TableDiff(displayName, "MODIFIED", colDiffs, idxChanges, sqlBlock));
                    fullSql.append("-- [MODIFIED TABLE] ").append(displayName).append("\n").append(sqlBlock).append("\n\n");
                }
            }
        }

        if (added == 0 && removed == 0 && modified == 0) {
            fullSql.append("-- Schemas are completely identical. No migration statements required.\n");
        }

        return new SchemaDiffReport(
                srcEp.profile().name() + " / " + safe(sourceDb),
                tgtEp.profile().name() + " / " + safe(targetDb),
                new SchemaDiffReport.DiffSummary(added, removed, modified, identical),
                tableDiffs,
                fullSql.toString()
        );
    }

    private Map<String, TableDetails> loadSchemaMap(ResolvedEndpoint ep, String db, String schema) {
        RdbmsDriver driver = driverRegistry.getRdbmsDriver(ep.profile().type());
        List<DatabaseObjectSummary> tables = driver.listTables(ep, db, schema).stream()
                .filter(t -> "TABLE".equalsIgnoreCase(t.type()) || "BASE TABLE".equalsIgnoreCase(t.type()))
                .limit(MAX_DIFF_TABLES)
                .toList();

        Map<String, TableDetails> map = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        int maxConcurrency = ep.profile().type() == DataSourceType.SQLITE ? 2 : 5;
        Semaphore permits = new Semaphore(maxConcurrency);
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<TableDetails>> futures = new ArrayList<>(tables.size());
            for (DatabaseObjectSummary t : tables) {
                futures.add(executor.submit(() -> {
                    permits.acquire();
                    try {
                        return driver.getTableDetails(ep, db, schema, t.name());
                    } catch (Exception ignored) {
                        return null;
                    } finally {
                        permits.release();
                    }
                }));
            }
            for (Future<TableDetails> f : futures) {
                try {
                    TableDetails details = f.get();
                    if (details != null) {
                        map.put(details.tableName(), details);
                    }
                } catch (Exception ignored) {}
            }
        }
        return map;
    }

    private String formatCol(TableDetails.ColumnSchema c) {
        StringBuilder sb = new StringBuilder(Objects.toString(c.typeName(), "TEXT"));
        if (c.size() > 0 && c.size() < 65535 && !sb.toString().contains("(")) {
            sb.append("(").append(c.size()).append(")");
        }
        if (!c.nullable()) sb.append(" NOT NULL");
        if (c.defaultValue() != null && !c.defaultValue().isBlank()) {
            sb.append(" DEFAULT ").append(c.defaultValue());
        }
        return sb.toString();
    }

    private String synthesizeCreateTable(TableDetails t, DataSourceType targetType) {
        String cols = t.columns().stream()
                .map(c -> "    " + quoteIdent(c.name(), targetType) + " " + formatCol(c) + (c.primaryKey() ? " PRIMARY KEY" : ""))
                .collect(Collectors.joining(",\n"));
        return "CREATE TABLE " + quoteIdent(t.tableName(), targetType) + " (\n" + cols + "\n);";
    }

    private String quoteIdent(String ident, DataSourceType type) {
        if (type == DataSourceType.SQLSERVER) {
            return "[" + ident.replace("]", "]]") + "]";
        }
        String q = (type == DataSourceType.MYSQL || type == DataSourceType.TIDB
                || type == DataSourceType.OCEANBASE || type == DataSourceType.CLICKHOUSE) ? "`" : "\"";
        return q + ident.replace(q, q + q) + q;
    }

    private String ensureSemicolon(String sql) {
        String trimmed = sql.trim();
        return trimmed.endsWith(";") ? trimmed : trimmed + ";";
    }

    private String safe(String s) {
        return (s == null || s.isBlank()) ? "default" : s;
    }
}
