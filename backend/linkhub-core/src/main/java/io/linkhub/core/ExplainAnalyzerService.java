package io.linkhub.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.SecurityGuardException;
import io.linkhub.common.model.ExplainPlanTree;
import io.linkhub.common.model.QueryExecuteRequest;
import io.linkhub.common.model.QueryResult;
import io.linkhub.common.model.SqlSafetyReport;
import io.linkhub.security.SqlSafetyAnalyzer;
import io.linkhub.spi.ResolvedEndpoint;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Parses database EXPLAIN outputs (SQLite, PostgreSQL JSON, MySQL JSON, generic tabular)
 * into a unified visual execution plan tree with automated full-table-scan bottleneck diagnostics.
 */
@Service
public class ExplainAnalyzerService {

    private static final Pattern SQLITE_SCAN = Pattern.compile("(?i)(SCAN|SEARCH)\\s+(\\S+)(?:\\s+USING\\s+(?:COVERING\\s+)?INDEX\\s+(\\S+))?");

    private final EndpointResolver endpointResolver;
    private final DriverRegistry driverRegistry;
    private final SqlSafetyAnalyzer safetyAnalyzer;
    private final ObjectMapper objectMapper;

    public ExplainAnalyzerService(
            EndpointResolver endpointResolver,
            DriverRegistry driverRegistry,
            SqlSafetyAnalyzer safetyAnalyzer,
            ObjectMapper objectMapper
    ) {
        this.endpointResolver = endpointResolver;
        this.driverRegistry = driverRegistry;
        this.safetyAnalyzer = safetyAnalyzer;
        this.objectMapper = objectMapper;
    }

    public ExplainPlanTree analyzeExplain(QueryExecuteRequest req) {
        ResolvedEndpoint endpoint = endpointResolver.resolveById(req.connectionId());
        SqlSafetyReport report = safetyAnalyzer.analyze(
                req.sql(), endpoint.profile().environment(), endpoint.profile().readOnly()
        );
        if (report.blockedByReadOnly() || report.writeOperation()) {
            throw new SecurityGuardException(
                    "EXPLAIN_WRITE_BLOCKED",
                    "Visual EXPLAIN only permits read-only SELECT queries to prevent unintended write or chained execution.",
                    report
            );
        }

        DataSourceType type = endpoint.profile().type();
        QueryResult raw = driverRegistry.getRdbmsDriver(type).explainQuery(
                endpoint, req.database(), req.schema(), req.sql(), req.executionId()
        );

        AtomicBoolean hasFullScan = new AtomicBoolean(false);
        Set<String> recommendations = new LinkedHashSet<>();
        List<ExplainPlanTree.PlanNode> roots = new ArrayList<>();
        StringBuilder rawText = new StringBuilder();

        if (type == DataSourceType.SQLITE) {
            parseSqlitePlan(raw, roots, hasFullScan, recommendations, rawText);
        } else if (type == DataSourceType.POSTGRESQL || type == DataSourceType.KINGBASE) {
            parsePostgresJsonPlan(raw, roots, hasFullScan, recommendations, rawText);
        } else if (type == DataSourceType.MYSQL || type == DataSourceType.OCEANBASE) {
            parseMysqlJsonPlan(raw, roots, hasFullScan, recommendations, rawText);
        } else {
            parseGenericTabularPlan(raw, roots, hasFullScan, recommendations, rawText);
        }

        if (recommendations.isEmpty()) {
            recommendations.add("Execution plan looks healthy — no obvious full-table scan bottlenecks detected.");
        }

        return new ExplainPlanTree(
                type.getDisplayName(),
                hasFullScan.get(),
                new ArrayList<>(recommendations),
                roots,
                rawText.toString()
        );
    }

    private void parseSqlitePlan(
            QueryResult raw,
            List<ExplainPlanTree.PlanNode> roots,
            AtomicBoolean hasFullScan,
            Set<String> recommendations,
            StringBuilder rawText
    ) {
        Map<String, List<ExplainPlanTree.PlanNode>> childrenByParent = new HashMap<>();
        List<Map.Entry<String, ExplainPlanTree.PlanNode>> all = new ArrayList<>();

        for (int i = 0; i < raw.rows().size(); i++) {
            List<Object> row = raw.rows().get(i);
            if (row == null || row.isEmpty()) continue;
            String id = row.get(0) != null ? String.valueOf(row.get(0)) : String.valueOf(i + 1);
            String parent = row.size() > 1 && row.get(1) != null ? String.valueOf(row.get(1)) : "0";
            String detail = row.size() >= 4 && row.get(3) != null
                    ? String.valueOf(row.get(3))
                    : String.valueOf(row.getLast());
            rawText.append(id).append(" (parent=").append(parent).append("): ").append(detail).append("\n");

            String accessType = "OTHER";
            String relation = null;
            String indexName = null;
            String warning = null;
            String op = detail;

            Matcher m = SQLITE_SCAN.matcher(detail);
            if (m.find()) {
                String verb = m.group(1).toUpperCase(Locale.ROOT);
                relation = m.group(2);
                indexName = m.group(3);
                if ("SCAN".equals(verb) && indexName == null) {
                    accessType = "FULL_SCAN";
                    op = "Full Table Scan";
                    warning = "Full table scan on '" + relation + "' — consider adding a selective index on filter/join columns.";
                    hasFullScan.set(true);
                    recommendations.add("Add an index on table '" + relation + "' to avoid full table scan.");
                } else {
                    accessType = "INDEX";
                    op = indexName != null ? "Index Search" : "Primary Key Lookup";
                }
            } else if (detail.toUpperCase(Locale.ROOT).contains("TEMP B-TREE")) {
                accessType = "SORT";
                op = "Temp B-Tree Sort / Group";
                recommendations.add("Query allocates a temporary B-Tree (" + detail + "); composite index covering ORDER BY/GROUP BY can eliminate sort overhead.");
            }

            List<ExplainPlanTree.PlanNode> childList = childrenByParent.computeIfAbsent(id, k -> new ArrayList<>());
            ExplainPlanTree.PlanNode node = new ExplainPlanTree.PlanNode(
                    id, op, relation, accessType, indexName, null, null, detail, warning, childList
            );
            all.add(Map.entry(parent, node));
        }

        for (var entry : all) {
            String parentId = entry.getKey();
            if ("0".equals(parentId) || !childrenByParent.containsKey(parentId)) {
                roots.add(entry.getValue());
            } else {
                childrenByParent.get(parentId).add(entry.getValue());
            }
        }
    }

    private void parsePostgresJsonPlan(
            QueryResult raw,
            List<ExplainPlanTree.PlanNode> roots,
            AtomicBoolean hasFullScan,
            Set<String> recommendations,
            StringBuilder rawText
    ) {
        StringBuilder jsonBuf = new StringBuilder();
        for (List<Object> row : raw.rows()) {
            if (!row.isEmpty() && row.getFirst() != null) jsonBuf.append(row.getFirst());
        }
        String json = jsonBuf.toString();
        rawText.append(json);
        try {
            JsonNode arr = objectMapper.readTree(json);
            AtomicInteger seq = new AtomicInteger(1);
            if (arr.isArray() && !arr.isEmpty()) {
                JsonNode plan = arr.get(0).path("Plan");
                if (!plan.isMissingNode()) {
                    roots.add(convertPgNode(plan, seq, hasFullScan, recommendations));
                    return;
                }
            }
        } catch (Exception ignored) {}
        parseGenericTabularPlan(raw, roots, hasFullScan, recommendations, new StringBuilder());
    }

    private ExplainPlanTree.PlanNode convertPgNode(
            JsonNode n,
            AtomicInteger seq,
            AtomicBoolean hasFullScan,
            Set<String> recommendations
    ) {
        String nodeType = n.path("Node Type").asText("Plan");
        String relation = n.hasNonNull("Relation Name") ? n.path("Relation Name").asText() : null;
        String indexName = n.hasNonNull("Index Name") ? n.path("Index Name").asText() : null;
        Double cost = n.hasNonNull("Total Cost") ? n.path("Total Cost").asDouble() : null;
        Long rows = n.hasNonNull("Plan Rows") ? n.path("Plan Rows").asLong() : null;
        String filter = n.hasNonNull("Filter") ? "Filter: " + n.path("Filter").asText() : nodeType;

        String upper = nodeType.toUpperCase(Locale.ROOT);
        String accessType = upper.contains("SEQ SCAN") ? "FULL_SCAN"
                : upper.contains("INDEX") ? "INDEX"
                : upper.contains("JOIN") ? "JOIN"
                : upper.contains("SORT") ? "SORT"
                : "OTHER";
        String warning = null;
        if ("FULL_SCAN".equals(accessType)) {
            hasFullScan.set(true);
            warning = "Sequential scan on '" + relation + "' (est. " + rows + " rows).";
            recommendations.add("Consider indexing filtered columns on '" + relation + "' to replace Seq Scan.");
        }

        List<ExplainPlanTree.PlanNode> children = new ArrayList<>();
        if (n.has("Plans") && n.get("Plans").isArray()) {
            for (JsonNode child : n.get("Plans")) {
                children.add(convertPgNode(child, seq, hasFullScan, recommendations));
            }
        }
        return new ExplainPlanTree.PlanNode(
                "pg-" + seq.getAndIncrement(), nodeType, relation, accessType, indexName, cost, rows, filter, warning, children
        );
    }

    private void parseMysqlJsonPlan(
            QueryResult raw,
            List<ExplainPlanTree.PlanNode> roots,
            AtomicBoolean hasFullScan,
            Set<String> recommendations,
            StringBuilder rawText
    ) {
        StringBuilder jsonBuf = new StringBuilder();
        for (List<Object> row : raw.rows()) {
            if (!row.isEmpty() && row.getFirst() != null) jsonBuf.append(row.getFirst());
        }
        String json = jsonBuf.toString();
        rawText.append(json);
        try {
            JsonNode root = objectMapper.readTree(json).path("query_block");
            if (!root.isMissingNode()) {
                AtomicInteger seq = new AtomicInteger(1);
                List<ExplainPlanTree.PlanNode> tableNodes = new ArrayList<>();
                collectMysqlTables(root, tableNodes, seq, hasFullScan, recommendations);
                Double cost = root.path("cost_info").has("query_cost") ? root.path("cost_info").path("query_cost").asDouble() : null;
                roots.add(new ExplainPlanTree.PlanNode(
                        "mysql-root", "MySQL Query Block", null, "OTHER", null, cost, null,
                        "select_id=" + root.path("select_id").asText("1"), null, tableNodes
                ));
                return;
            }
        } catch (Exception ignored) {}
        parseGenericTabularPlan(raw, roots, hasFullScan, recommendations, new StringBuilder());
    }

    private void collectMysqlTables(
            JsonNode node,
            List<ExplainPlanTree.PlanNode> out,
            AtomicInteger seq,
            AtomicBoolean hasFullScan,
            Set<String> recommendations
    ) {
        if (node.isObject()) {
            if (node.has("table")) {
                JsonNode t = node.get("table");
                String name = t.path("table_name").asText();
                String access = t.path("access_type").asText("ALL");
                String key = t.hasNonNull("key") ? t.path("key").asText() : null;
                Long rows = t.has("rows_examined_per_scan") ? t.path("rows_examined_per_scan").asLong() : null;
                boolean isFull = "ALL".equalsIgnoreCase(access);
                String warning = null;
                if (isFull) {
                    hasFullScan.set(true);
                    warning = "MySQL access_type=ALL (Full Table Scan) on '" + name + "'.";
                    recommendations.add("Add index on '" + name + "' to eliminate access_type=ALL full scan.");
                }
                out.add(new ExplainPlanTree.PlanNode(
                        "mysql-" + seq.getAndIncrement(),
                        "Table Access (" + access + ")",
                        name,
                        isFull ? "FULL_SCAN" : (key != null ? "INDEX" : "OTHER"),
                        key,
                        null,
                        rows,
                        t.path("attached_condition").asText(access),
                        warning,
                        List.of()
                ));
            }
            node.fields().forEachRemaining(e -> {
                if (!"table".equals(e.getKey())) collectMysqlTables(e.getValue(), out, seq, hasFullScan, recommendations);
            });
        } else if (node.isArray()) {
            for (JsonNode item : node) collectMysqlTables(item, out, seq, hasFullScan, recommendations);
        }
    }

    private void parseGenericTabularPlan(
            QueryResult raw,
            List<ExplainPlanTree.PlanNode> roots,
            AtomicBoolean hasFullScan,
            Set<String> recommendations,
            StringBuilder rawText
    ) {
        for (int i = 0; i < raw.rows().size(); i++) {
            String line = raw.rows().get(i).stream().map(v -> v == null ? "" : String.valueOf(v)).reduce((a, b) -> a + " | " + b).orElse("");
            rawText.append(line).append("\n");
            boolean isFull = line.toUpperCase(Locale.ROOT).contains("FULL") || line.toUpperCase(Locale.ROOT).contains("SEQ SCAN");
            if (isFull) {
                hasFullScan.set(true);
                recommendations.add("Step #" + (i + 1) + " indicates a full scan; review indexing strategy.");
            }
            roots.add(new ExplainPlanTree.PlanNode(
                    "step-" + (i + 1),
                    "Plan Step #" + (i + 1),
                    null,
                    isFull ? "FULL_SCAN" : "OTHER",
                    null,
                    null,
                    null,
                    line,
                    isFull ? "Potential full scan detected" : null,
                    List.of()
            ));
        }
    }
}
