package io.linkhub.driver.vector;

import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.model.ConnectionTestResult;
import io.linkhub.common.model.VectorCollectionInfo;
import io.linkhub.common.model.VectorSearchHit;
import io.linkhub.common.model.VectorSearchRequest;
import io.linkhub.spi.ResolvedEndpoint;
import io.linkhub.spi.VectorDriver;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * PgVector engine discovering PostgreSQL tables with vector(N) columns
 * and executing parameterized Cosine (<=>) ANN similarity search.
 */
@Component
public class PgVectorDriver implements VectorDriver {

    private static final Pattern DIM_PATTERN = Pattern.compile("vector\\((\\d+)\\)");

    @Override
    public Set<DataSourceType> supportedTypes() {
        return Set.of(DataSourceType.PGVECTOR);
    }

    @Override
    public ConnectionTestResult testConnection(ResolvedEndpoint endpoint) {
        long start = System.currentTimeMillis();
        try (Connection conn = openConnection(endpoint);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT extversion FROM pg_extension WHERE extname = 'vector'")) {
            long latency = System.currentTimeMillis() - start;
            String pgVer = conn.getMetaData().getDatabaseProductVersion();
            String vecVer = rs.next() ? rs.getString(1) : "not installed";
            return new ConnectionTestResult(
                    true,
                    latency,
                    "PostgreSQL " + pgVer + " (pgvector " + vecVer + ")",
                    null,
                    "Connected to PgVector in " + latency + "ms",
                    Map.of("pgvector", vecVer)
            );
        } catch (Exception e) {
            return new ConnectionTestResult(false, System.currentTimeMillis() - start, null, null, e.getMessage(), Map.of());
        }
    }

    @Override
    public List<VectorCollectionInfo> listCollections(ResolvedEndpoint endpoint) {
        String sql = """
                SELECT n.nspname AS schema_name,
                       c.relname AS table_name,
                       a.attname AS col_name,
                       format_type(a.atttypid, a.atttypmod) AS vec_type,
                       GREATEST(c.reltuples::bigint, 0) AS est_rows
                FROM pg_attribute a
                JOIN pg_class c ON c.oid = a.attrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE a.attnum > 0 AND NOT a.attisdropped
                  AND c.relkind IN ('r', 'p')
                  AND n.nspname NOT IN ('pg_catalog', 'information_schema')
                  AND format_type(a.atttypid, a.atttypmod) LIKE 'vector%'
                ORDER BY c.relname ASC, a.attname ASC
                """;
        List<VectorCollectionInfo> list = new ArrayList<>();
        try (Connection conn = openConnection(endpoint);
             Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                String schema = rs.getString("schema_name");
                String table = rs.getString("table_name");
                String col = rs.getString("col_name");
                String vecType = rs.getString("vec_type");
                long rows = rs.getLong("est_rows");
                int dim = parseDimension(vecType);
                String collectionId = schema + "." + table + ":" + col;
                list.add(new VectorCollectionInfo(
                        collectionId,
                        rows,
                        dim,
                        "Cosine (<=>)",
                        "active",
                        Map.of("schema", schema, "table", table, "vectorColumn", col)
                ));
            }
            return list;
        } catch (SQLException e) {
            throw new LinkHubException("PGVECTOR_LIST_ERROR", "Failed to list pgvector tables: " + e.getMessage(), e);
        }
    }

    @Override
    public VectorCollectionInfo describeCollection(ResolvedEndpoint endpoint, String collectionName) {
        return listCollections(endpoint).stream()
                .filter(c -> c.name().equals(collectionName))
                .findFirst()
                .orElseThrow(() -> new LinkHubException("PGVECTOR_NOT_FOUND", "Vector table not found: " + collectionName));
    }

    @Override
    public List<VectorSearchHit> search(ResolvedEndpoint endpoint, VectorSearchRequest request) {
        // Collection identifier format: schema.table:vector_column
        String[] parts = request.collectionName().split(":", 2);
        if (parts.length != 2) {
            throw new LinkHubException("PGVECTOR_INVALID_COLLECTION", "Expected collection format schema.table:vector_column");
        }
        String[] tableParts = parts[0].split("\\.", 2);
        String schema = tableParts.length == 2 ? tableParts[0] : "public";
        String table = tableParts.length == 2 ? tableParts[1] : tableParts[0];
        String vecCol = parts[1];

        String vecLiteral = "[" + request.vector().stream().map(String::valueOf).collect(Collectors.joining(",")) + "]";
        String sql = "SELECT *, (1 - (" + quote(vecCol) + " <=> ?::vector)) AS _lh_score "
                + "FROM " + quote(schema) + "." + quote(table)
                + " ORDER BY " + quote(vecCol) + " <=> ?::vector LIMIT ?";

        List<VectorSearchHit> hits = new ArrayList<>();
        try (Connection conn = openConnection(endpoint);
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, vecLiteral);
            ps.setString(2, vecLiteral);
            ps.setInt(3, request.effectiveTopK());
            try (ResultSet rs = ps.executeQuery()) {
                ResultSetMetaData meta = rs.getMetaData();
                int cols = meta.getColumnCount();
                int idx = 0;
                while (rs.next()) {
                    idx++;
                    Map<String, Object> payload = new LinkedHashMap<>();
                    String id = String.valueOf(idx);
                    double score = 0.0;
                    for (int i = 1; i <= cols; i++) {
                        String label = meta.getColumnLabel(i);
                        Object val = rs.getObject(i);
                        if ("_lh_score".equals(label)) {
                            score = val instanceof Number n ? n.doubleValue() : 0.0;
                        } else if (label.equals(vecCol) && !request.withVector()) {
                            continue;
                        } else {
                            if ("id".equalsIgnoreCase(label) && val != null) {
                                id = String.valueOf(val);
                            }
                            payload.put(label, val != null ? val.toString() : null);
                        }
                    }
                    hits.add(new VectorSearchHit(id, score, payload, null));
                }
            }
            return hits;
        } catch (SQLException e) {
            throw new LinkHubException("PGVECTOR_SEARCH_ERROR", "PgVector search failed: " + e.getMessage(), e);
        }
    }

    @Override
    public void closeConnection(String connectionId) {}

    private Connection openConnection(ResolvedEndpoint endpoint) throws SQLException {
        int port = endpoint.effectivePort() > 0 ? endpoint.effectivePort() : 5432;
        String db = endpoint.profile().databaseName().isBlank() ? "postgres" : endpoint.profile().databaseName();
        String ssl = endpoint.profile().sslEnabled() ? "?sslmode=require" : "";
        String url = String.format("jdbc:postgresql://%s:%d/%s%s", endpoint.effectiveHost(), port, db, ssl);
        return DriverManager.getConnection(url, endpoint.profile().username(), endpoint.secrets().password());
    }

    private int parseDimension(String vecType) {
        if (vecType == null) return 0;
        Matcher m = DIM_PATTERN.matcher(vecType);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private String quote(String ident) {
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }
}
