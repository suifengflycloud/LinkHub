package io.linkhub.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.enums.SqlRiskLevel;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.model.ConnectionProfile;
import io.linkhub.common.model.DataImportResult;
import io.linkhub.common.model.QueryExecuteRequest;
import io.linkhub.common.model.QueryResult;
import io.linkhub.spi.ResolvedEndpoint;
import io.linkhub.storage.AuditLogRepository;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * Streaming batch export (CSV / JSON / SQL INSERT) and transactional batch import (CSV / JSON)
 * with Read-Only guardrails and tamper-evident audit logging.
 */
@Service
public class DataTransferService {

    private static final TypeReference<List<Map<String, Object>>> JSON_LIST_TYPE = new TypeReference<>() {};

    private final LinkHubWorkspaceService workspaceService;
    private final EndpointResolver endpointResolver;
    private final DriverRegistry driverRegistry;
    private final AuditLogRepository auditLogRepository;
    private final ObjectMapper objectMapper;

    public DataTransferService(
            LinkHubWorkspaceService workspaceService,
            EndpointResolver endpointResolver,
            DriverRegistry driverRegistry,
            AuditLogRepository auditLogRepository,
            ObjectMapper objectMapper
    ) {
        this.workspaceService = workspaceService;
        this.endpointResolver = endpointResolver;
        this.driverRegistry = driverRegistry;
        this.auditLogRepository = auditLogRepository;
        this.objectMapper = objectMapper;
    }

    public void exportTable(
            String connectionId,
            String database,
            String schema,
            String tableName,
            String format,
            int maxRows,
            boolean maskSensitiveData,
            OutputStream out
    ) throws IOException {
        ResolvedEndpoint ep = endpointResolver.resolveById(connectionId);
        String q = ep.profile().type() == DataSourceType.MYSQL || ep.profile().type() == DataSourceType.TIDB ? "`" : "\"";
        String sql = "SELECT * FROM " + q + tableName.replace(q, q + q) + q;

        QueryResult result = workspaceService.executeSql(new QueryExecuteRequest(
                connectionId, database, schema, sql, Math.max(1, Math.min(maxRows, 100_000)), 0, maskSensitiveData, false, null
        ));

        String fmt = format == null ? "csv" : format.trim().toLowerCase(Locale.ROOT);
        try (Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8)) {
            switch (fmt) {
                case "json" -> writeJson(result, writer);
                case "sql" -> writeSqlInserts(result, tableName, q, writer);
                default -> writeCsv(result, writer);
            }
            writer.flush();
        }

        auditLogRepository.append(
                "DATA_EXPORT_" + fmt.toUpperCase(Locale.ROOT),
                ep.profile().id(),
                ep.profile().name(),
                ep.profile().environment().name(),
                SqlRiskLevel.SAFE,
                "Exported " + result.rows().size() + " rows from " + tableName + " as " + fmt.toUpperCase(Locale.ROOT),
                "masked=" + maskSensitiveData,
                true,
                result.executionTimeMs()
        );
    }

    public DataImportResult importData(
            String connectionId,
            String database,
            String schema,
            String tableName,
            String format,
            InputStream inputStream
    ) throws IOException {
        ResolvedEndpoint ep = endpointResolver.resolveById(connectionId);
        ConnectionProfile profile = ep.profile();
        if (profile.readOnly()) {
            throw new LinkHubException("READ_ONLY_BLOCKED", "Batch data import is blocked while Read-Only mode is active.");
        }

        long start = System.currentTimeMillis();
        String fmt = format == null ? "csv" : format.trim().toLowerCase(Locale.ROOT);
        List<String> columns;
        List<List<Object>> rows;

        if ("json".equals(fmt)) {
            List<Map<String, Object>> list = objectMapper.readValue(inputStream, JSON_LIST_TYPE);
            if (list.isEmpty()) {
                return new DataImportResult(tableName, 0, 0, 0, List.of());
            }
            Set<String> colSet = new LinkedHashSet<>();
            list.forEach(m -> colSet.addAll(m.keySet()));
            columns = new ArrayList<>(colSet);
            rows = new ArrayList<>(list.size());
            for (Map<String, Object> item : list) {
                List<Object> row = new ArrayList<>(columns.size());
                for (String col : columns) row.add(item.get(col));
                rows.add(row);
            }
        } else {
            List<List<String>> parsed = parseCsv(inputStream);
            if (parsed.size() < 2) {
                return new DataImportResult(tableName, 0, 0, 0, List.of());
            }
            columns = parsed.getFirst().stream().map(String::trim).toList();
            rows = new ArrayList<>(parsed.size() - 1);
            for (int i = 1; i < parsed.size(); i++) {
                List<String> rawRow = parsed.get(i);
                List<Object> typed = new ArrayList<>(columns.size());
                for (int c = 0; c < columns.size(); c++) {
                    String val = c < rawRow.size() ? rawRow.get(c) : null;
                    typed.add((val == null || val.isEmpty() || "NULL".equalsIgnoreCase(val)) ? null : val);
                }
                rows.add(typed);
            }
        }

        int inserted = driverRegistry.getRdbmsDriver(profile.type())
                .insertBatch(ep, database, schema, tableName, columns, rows);
        long elapsed = System.currentTimeMillis() - start;

        auditLogRepository.append(
                "DATA_IMPORT_" + fmt.toUpperCase(Locale.ROOT),
                profile.id(),
                profile.name(),
                profile.environment().name(),
                SqlRiskLevel.MEDIUM,
                "Imported " + inserted + " rows into " + tableName,
                "columns=" + String.join(",", columns),
                true,
                elapsed
        );

        return new DataImportResult(tableName, rows.size(), inserted, elapsed, columns);
    }

    private void writeCsv(QueryResult result, Writer writer) throws IOException {
        writer.write(result.columns().stream().map(c -> escapeCsv(c.label())).collect(Collectors.joining(",")));
        writer.write("\n");
        for (List<Object> row : result.rows()) {
            writer.write(row.stream().map(v -> v == null ? "" : escapeCsv(String.valueOf(v))).collect(Collectors.joining(",")));
            writer.write("\n");
        }
    }

    private void writeJson(QueryResult result, Writer writer) throws IOException {
        List<Map<String, Object>> objects = new ArrayList<>(result.rows().size());
        for (List<Object> row : result.rows()) {
            Map<String, Object> obj = new java.util.LinkedHashMap<>();
            for (int i = 0; i < result.columns().size(); i++) {
                obj.put(result.columns().get(i).label(), i < row.size() ? row.get(i) : null);
            }
            objects.add(obj);
        }
        writer.write(objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(objects));
    }

    private void writeSqlInserts(QueryResult result, String tableName, String q, Writer writer) throws IOException {
        String cols = result.columns().stream()
                .map(c -> q + c.label().replace(q, q + q) + q)
                .collect(Collectors.joining(", "));
        writer.write("-- LinkHub SQL Dump for " + tableName + " (" + result.rows().size() + " rows)\n");
        for (List<Object> row : result.rows()) {
            String vals = row.stream().map(this::formatSqlLiteral).collect(Collectors.joining(", "));
            writer.write("INSERT INTO " + q + tableName + q + " (" + cols + ") VALUES (" + vals + ");\n");
        }
    }

    private String formatSqlLiteral(Object v) {
        if (v == null) return "NULL";
        if (v instanceof Number || v instanceof Boolean) return String.valueOf(v);
        return "'" + String.valueOf(v).replace("'", "''") + "'";
    }

    private String escapeCsv(String s) {
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    private List<List<String>> parseCsv(InputStream in) throws IOException {
        List<List<String>> records = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                records.add(splitCsvLine(line));
            }
        }
        return records;
    }

    private List<String> splitCsvLine(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    cur.append(c);
                }
            } else {
                if (c == '"') {
                    inQuotes = true;
                } else if (c == ',') {
                    fields.add(cur.toString());
                    cur.setLength(0);
                } else {
                    cur.append(c);
                }
            }
        }
        fields.add(cur.toString());
        return fields;
    }
}
