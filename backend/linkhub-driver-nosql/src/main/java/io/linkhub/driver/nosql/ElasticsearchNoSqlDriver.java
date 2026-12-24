package io.linkhub.driver.nosql;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.model.ConnectionTestResult;
import io.linkhub.common.model.NoSqlKeyEntry;
import io.linkhub.spi.NoSqlDriver;
import io.linkhub.spi.ResolvedEndpoint;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Lightweight Java 21 HttpClient Elasticsearch / OpenSearch driver supporting
 * index browsing, sample document inspection, and REST DSL console execution.
 */
@Component
public class ElasticsearchNoSqlDriver implements NoSqlDriver {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();
    private final ObjectMapper objectMapper;

    public ElasticsearchNoSqlDriver(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public Set<DataSourceType> supportedTypes() {
        return Set.of(DataSourceType.ELASTICSEARCH);
    }

    @Override
    public ConnectionTestResult testConnection(ResolvedEndpoint endpoint) {
        long start = System.currentTimeMillis();
        try {
            JsonNode root = send(endpoint, "GET", "/", null);
            long latency = System.currentTimeMillis() - start;
            String cluster = root.path("cluster_name").asText("elasticsearch");
            String version = root.path("version").path("number").asText("unknown");
            return new ConnectionTestResult(
                    true,
                    latency,
                    "Elasticsearch " + version + " (" + cluster + ")",
                    null,
                    "Connected to cluster '" + cluster + "' in " + latency + "ms",
                    Map.of("cluster", cluster, "version", version)
            );
        } catch (Exception e) {
            return new ConnectionTestResult(false, System.currentTimeMillis() - start, null, null, e.getMessage(), Map.of());
        }
    }

    @Override
    public List<NoSqlKeyEntry> scanKeys(ResolvedEndpoint endpoint, String pattern, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        String indexPattern = (pattern == null || pattern.isBlank()) ? "*" : pattern.trim();
        String path = "/_cat/indices/" + URLEncoder.encode(indexPattern, StandardCharsets.UTF_8) + "?format=json&bytes=b";
        JsonNode arr = send(endpoint, "GET", path, null);
        List<NoSqlKeyEntry> list = new ArrayList<>();
        if (arr.isArray()) {
            for (JsonNode node : arr) {
                String idx = node.path("index").asText();
                String health = node.path("health").asText("index");
                long docs = node.path("docs.count").asLong(0);
                long bytes = node.path("store.size").asLong(0);
                list.add(new NoSqlKeyEntry(idx, health, docs, bytes, null));
                if (list.size() >= safeLimit) break;
            }
        }
        return list;
    }

    @Override
    public NoSqlKeyEntry getKeyDetail(ResolvedEndpoint endpoint, String indexName) {
        String encoded = URLEncoder.encode(indexName, StandardCharsets.UTF_8);
        JsonNode resp = send(endpoint, "POST", "/" + encoded + "/_search", "{\"size\":30,\"query\":{\"match_all\":{}}}");
        long total = resp.path("hits").path("total").path("value").asLong(0);
        List<Map<String, Object>> hits = new ArrayList<>();
        for (JsonNode hit : resp.path("hits").path("hits")) {
            hits.add(objectMapper.convertValue(hit, MAP_TYPE));
        }
        return new NoSqlKeyEntry(indexName, "index", total, null, hits);
    }

    @Override
    public void setKeyValue(ResolvedEndpoint endpoint, String indexName, String jsonDoc, Long ttlSeconds) {
        String encoded = URLEncoder.encode(indexName, StandardCharsets.UTF_8);
        send(endpoint, "POST", "/" + encoded + "/_doc", jsonDoc);
    }

    @Override
    public boolean deleteKey(ResolvedEndpoint endpoint, String indexOrDocPath) {
        String target = indexOrDocPath.startsWith("/") ? indexOrDocPath : "/" + indexOrDocPath;
        send(endpoint, "DELETE", target, null);
        return true;
    }

    /**
     * Supports REST DSL format:
     *   GET /_cluster/health
     *   POST /my_index/_search
     *   {"query": {"match_all": {}}}
     */
    @Override
    public String executeCommand(ResolvedEndpoint endpoint, String dslCommand) {
        if (dslCommand == null || dslCommand.isBlank()) return "{}";
        String trimmed = dslCommand.trim();
        String method = "GET";
        String path = "/_cluster/health";
        String body = null;

        int firstNewline = trimmed.indexOf('\n');
        String firstLine = firstNewline >= 0 ? trimmed.substring(0, firstNewline).trim() : trimmed;
        if (firstNewline >= 0) {
            body = trimmed.substring(firstNewline + 1).trim();
            if (body.isEmpty()) body = null;
        }

        String[] parts = firstLine.split("\\s+", 2);
        if (parts.length == 2 && List.of("GET", "POST", "PUT", "DELETE", "HEAD").contains(parts[0].toUpperCase())) {
            method = parts[0].toUpperCase();
            path = parts[1].startsWith("/") ? parts[1] : "/" + parts[1];
        } else if (firstLine.startsWith("{")) {
            method = "POST";
            path = "/_search";
            body = trimmed;
        } else {
            path = firstLine.startsWith("/") ? firstLine : "/" + firstLine;
        }

        if (endpoint.profile().readOnly() && !isReadOnlyEsRequest(method, path)) {
            throw new LinkHubException("READ_ONLY_BLOCKED",
                    "Elasticsearch " + method + " " + path + " is blocked while Read-Only mode is active.");
        }

        JsonNode res = send(endpoint, method, path, body);
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(res);
        } catch (Exception e) {
            return res.toString();
        }
    }

    private boolean isReadOnlyEsRequest(String method, String path) {
        if ("GET".equals(method) || "HEAD".equals(method)) return true;
        if ("POST".equals(method)) {
            String cleanPath = path.contains("?") ? path.substring(0, path.indexOf('?')) : path;
            return cleanPath.endsWith("/_search")
                    || cleanPath.endsWith("/_msearch")
                    || cleanPath.endsWith("/_count")
                    || cleanPath.endsWith("/_explain")
                    || cleanPath.endsWith("/_analyze")
                    || cleanPath.endsWith("/_validate/query");
        }
        return false;
    }

    @Override
    public Map<String, String> getServerInfo(ResolvedEndpoint endpoint) {
        JsonNode health = send(endpoint, "GET", "/_cluster/health", null);
        Map<String, String> map = new LinkedHashMap<>();
        health.fields().forEachRemaining(e -> map.put(e.getKey(), e.getValue().asText()));
        return map;
    }

    @Override
    public void closeConnection(String connectionId) {
        // Managed by HttpClient
    }

    private JsonNode send(ResolvedEndpoint endpoint, String method, String path, String body) {
        try {
            if (path == null || !path.startsWith("/") || path.startsWith("//") || path.contains("\r") || path.contains("\n")) {
                throw new LinkHubException("ES_INVALID_PATH", "Invalid Elasticsearch request path");
            }
            String scheme = endpoint.profile().sslEnabled() ? "https" : "http";
            int port = endpoint.effectivePort() > 0 ? endpoint.effectivePort() : 9200;
            String expectedHost = endpoint.effectiveHost();
            URI uri = URI.create(scheme + "://" + expectedHost + ":" + port + path);
            if (!expectedHost.equalsIgnoreCase(uri.getHost()) || uri.getRawUserInfo() != null) {
                throw new LinkHubException("ES_INVALID_PATH", "Elasticsearch request path attempted host override");
            }

            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(uri)
                    .timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json");

            if (body != null && !body.isBlank()) {
                req.header("Content-Type", "application/json");
                req.method(method, HttpRequest.BodyPublishers.ofString(body));
            } else {
                req.method(method, HttpRequest.BodyPublishers.noBody());
            }

            applyAuth(req, endpoint);
            HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) {
                throw new LinkHubException("ES_HTTP_" + resp.statusCode(), resp.body());
            }
            return resp.body() == null || resp.body().isBlank()
                    ? objectMapper.createObjectNode()
                    : objectMapper.readTree(resp.body());
        } catch (LinkHubException e) {
            throw e;
        } catch (Exception e) {
            throw new LinkHubException("ES_ERROR", "Elasticsearch request failed: " + e.getMessage(), e);
        }
    }

    private void applyAuth(HttpRequest.Builder req, ResolvedEndpoint endpoint) {
        String apiKey = endpoint.secrets().apiToken();
        if (apiKey != null && !apiKey.isBlank()) {
            req.header("Authorization", "ApiKey " + apiKey.trim());
            return;
        }
        String user = endpoint.profile().username();
        String pass = endpoint.secrets().password();
        if (user != null && !user.isBlank()) {
            String creds = user + ":" + (pass == null ? "" : pass);
            req.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(creds.getBytes(StandardCharsets.UTF_8)));
        }
    }
}
