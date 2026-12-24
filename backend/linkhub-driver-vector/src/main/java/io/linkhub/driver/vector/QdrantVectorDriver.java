package io.linkhub.driver.vector;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.model.ConnectionTestResult;
import io.linkhub.common.model.VectorCollectionInfo;
import io.linkhub.common.model.VectorSearchHit;
import io.linkhub.common.model.VectorSearchRequest;
import io.linkhub.spi.ResolvedEndpoint;
import io.linkhub.spi.VectorDriver;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Lightweight Java 21 HttpClient-based Vector DB engine for Qdrant REST API
 * supporting collection discovery, schema inspection, and ANN similarity search.
 */
@Component
public class QdrantVectorDriver implements VectorDriver {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();
    private final ObjectMapper objectMapper;

    public QdrantVectorDriver(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public Set<DataSourceType> supportedTypes() {
        return Set.of(DataSourceType.QDRANT);
    }

    @Override
    public ConnectionTestResult testConnection(ResolvedEndpoint endpoint) {
        long start = System.currentTimeMillis();
        try {
            JsonNode root = sendGet(endpoint, "/");
            long latency = System.currentTimeMillis() - start;
            String title = root.path("title").asText("Qdrant");
            String version = root.path("version").asText("unknown");
            return new ConnectionTestResult(
                    true,
                    latency,
                    title + " " + version,
                    null,
                    "Connected to Qdrant in " + latency + "ms",
                    Map.of("version", version)
            );
        } catch (Exception e) {
            return new ConnectionTestResult(false, System.currentTimeMillis() - start, null, null, e.getMessage(), Map.of());
        }
    }

    @Override
    public List<VectorCollectionInfo> listCollections(ResolvedEndpoint endpoint) {
        JsonNode root = sendGet(endpoint, "/collections");
        List<VectorCollectionInfo> list = new ArrayList<>();
        for (JsonNode item : root.path("result").path("collections")) {
            String name = item.path("name").asText();
            try {
                list.add(describeCollection(endpoint, name));
            } catch (Exception e) {
                list.add(new VectorCollectionInfo(name, 0, 0, "Cosine", "unknown", Map.of()));
            }
        }
        return list;
    }

    @Override
    public VectorCollectionInfo describeCollection(ResolvedEndpoint endpoint, String collectionName) {
        String encoded = encodePathSegment(collectionName);
        JsonNode result = sendGet(endpoint, "/collections/" + encoded).path("result");
        long points = result.path("points_count").asLong(0);
        String status = result.path("status").asText("green");
        JsonNode vectorsCfg = result.path("config").path("params").path("vectors");
        int dim = vectorsCfg.path("size").asInt(0);
        String distance = vectorsCfg.path("distance").asText("Cosine");
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("indexedVectorsCount", result.path("indexed_vectors_count").asLong(0));
        meta.put("segmentsCount", result.path("segments_count").asInt(0));
        return new VectorCollectionInfo(collectionName, points, dim, distance, status, meta);
    }

    @Override
    public List<VectorSearchHit> search(ResolvedEndpoint endpoint, VectorSearchRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("vector", request.vector());
        body.put("limit", request.effectiveTopK());
        body.put("with_payload", request.withPayload());
        body.put("with_vector", request.withVector());
        if (request.filter() != null && !request.filter().isEmpty()) {
            body.put("filter", request.filter());
        }
        String encoded = encodePathSegment(request.collectionName());
        JsonNode resp = sendPost(endpoint, "/collections/" + encoded + "/points/search", body);
        List<VectorSearchHit> hits = new ArrayList<>();
        for (JsonNode hit : resp.path("result")) {
            String id = hit.path("id").asText();
            double score = hit.path("score").asDouble();
            Map<String, Object> payload = hit.hasNonNull("payload")
                    ? objectMapper.convertValue(hit.get("payload"), MAP_TYPE)
                    : Map.of();
            List<Double> vec = null;
            if (hit.hasNonNull("vector") && hit.get("vector").isArray()) {
                vec = new ArrayList<>();
                for (JsonNode v : hit.get("vector")) vec.add(v.asDouble());
            }
            hits.add(new VectorSearchHit(id, score, payload, vec));
        }
        return hits;
    }

    @Override
    public void closeConnection(String connectionId) {
        // Stateless HTTP/2 connection pool managed by HttpClient
    }

    private JsonNode sendGet(ResolvedEndpoint endpoint, String path) {
        try {
            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl(endpoint) + path))
                    .timeout(Duration.ofSeconds(15))
                    .GET();
            applyAuth(req, endpoint);
            HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) {
                throw new LinkHubException("QDRANT_HTTP_" + resp.statusCode(), resp.body());
            }
            return objectMapper.readTree(resp.body());
        } catch (LinkHubException e) {
            throw e;
        } catch (Exception e) {
            throw new LinkHubException("QDRANT_ERROR", "Qdrant request failed: " + e.getMessage(), e);
        }
    }

    private JsonNode sendPost(ResolvedEndpoint endpoint, String path, Object payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl(endpoint) + path))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json));
            applyAuth(req, endpoint);
            HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) {
                throw new LinkHubException("QDRANT_HTTP_" + resp.statusCode(), resp.body());
            }
            return objectMapper.readTree(resp.body());
        } catch (LinkHubException e) {
            throw e;
        } catch (Exception e) {
            throw new LinkHubException("QDRANT_ERROR", "Qdrant search failed: " + e.getMessage(), e);
        }
    }

    private void applyAuth(HttpRequest.Builder req, ResolvedEndpoint endpoint) {
        String apiKey = endpoint.secrets().apiToken();
        if (apiKey == null || apiKey.isBlank()) {
            apiKey = endpoint.secrets().password();
        }
        if (apiKey != null && !apiKey.isBlank()) {
            req.header("api-key", apiKey);
        }
    }

    private String baseUrl(ResolvedEndpoint endpoint) {
        String scheme = endpoint.profile().sslEnabled() ? "https" : "http";
        int port = endpoint.effectivePort() > 0 ? endpoint.effectivePort() : 6333;
        return scheme + "://" + endpoint.effectiveHost() + ":" + port;
    }

    private String encodePathSegment(String segment) {
        if (segment == null || segment.isBlank()) {
            throw new LinkHubException("QDRANT_INVALID_COLLECTION", "Collection name cannot be empty");
        }
        return java.net.URLEncoder.encode(segment.trim(), java.nio.charset.StandardCharsets.UTF_8)
                .replace("+", "%20");
    }
}
