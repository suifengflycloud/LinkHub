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
 * Milvus 2.4+ & Zilliz Cloud Vector Engine powered by Milvus v2 RESTful API (/v2/vectordb).
 * Zero heavyweight gRPC bloat, native TLS + Bearer token / username:password auth.
 */
@Component
public class MilvusVectorDriver implements VectorDriver {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final ObjectMapper objectMapper;

    public MilvusVectorDriver(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public Set<DataSourceType> supportedTypes() {
        return Set.of(DataSourceType.MILVUS);
    }

    @Override
    public ConnectionTestResult testConnection(ResolvedEndpoint endpoint) {
        long start = System.currentTimeMillis();
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            if (!endpoint.profile().databaseName().isBlank()) {
                body.put("dbName", endpoint.profile().databaseName());
            }
            JsonNode resp = post(endpoint, "/v2/vectordb/collections/list", body);
            long latency = System.currentTimeMillis() - start;
            int count = resp.path("data").isArray() ? resp.path("data").size() : 0;
            return new ConnectionTestResult(
                    true,
                    latency,
                    "Milvus v2 REST Engine",
                    null,
                    "Connected to Milvus (" + count + " collections) in " + latency + "ms",
                    Map.of("collections", String.valueOf(count))
            );
        } catch (Exception e) {
            return new ConnectionTestResult(false, System.currentTimeMillis() - start, null, null, e.getMessage(), Map.of());
        }
    }

    @Override
    public List<VectorCollectionInfo> listCollections(ResolvedEndpoint endpoint) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (!endpoint.profile().databaseName().isBlank()) {
            body.put("dbName", endpoint.profile().databaseName());
        }
        JsonNode resp = post(endpoint, "/v2/vectordb/collections/list", body);
        List<VectorCollectionInfo> result = new ArrayList<>();
        if (resp.path("data").isArray()) {
            for (JsonNode nameNode : resp.path("data")) {
                String name = nameNode.asText();
                try {
                    result.add(describeCollection(endpoint, name));
                } catch (Exception e) {
                    result.add(new VectorCollectionInfo(name, 0, 0, "COSINE", "loaded", Map.of()));
                }
            }
        }
        return result;
    }

    @Override
    public VectorCollectionInfo describeCollection(ResolvedEndpoint endpoint, String collectionName) {
        Map<String, Object> req = new LinkedHashMap<>();
        if (!endpoint.profile().databaseName().isBlank()) {
            req.put("dbName", endpoint.profile().databaseName());
        }
        req.put("collectionName", collectionName);

        JsonNode desc = post(endpoint, "/v2/vectordb/collections/describe", req).path("data");
        long rowCount = 0;
        try {
            JsonNode stats = post(endpoint, "/v2/vectordb/collections/get_stats", req).path("data");
            rowCount = stats.path("rowCount").asLong(0);
        } catch (Exception ignored) {}

        int dim = 0;
        String vectorField = "vector";
        for (JsonNode field : desc.path("fields")) {
            String type = field.path("type").asText("");
            if (type.toLowerCase().contains("vector")) {
                vectorField = field.path("name").asText("vector");
                for (JsonNode param : field.path("params")) {
                    if ("dim".equals(param.path("key").asText())) {
                        dim = param.path("value").asInt(0);
                    }
                }
            }
        }

        String metric = "COSINE";
        if (desc.path("indexes").isArray() && !desc.path("indexes").isEmpty()) {
            metric = desc.path("indexes").get(0).path("metricType").asText("COSINE");
        }

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("vectorField", vectorField);
        meta.put("description", desc.path("description").asText(""));
        return new VectorCollectionInfo(collectionName, rowCount, dim, metric, desc.path("load").asText("Ready"), meta);
    }

    @Override
    public List<VectorSearchHit> search(ResolvedEndpoint endpoint, VectorSearchRequest request) {
        Map<String, Object> req = new LinkedHashMap<>();
        if (!endpoint.profile().databaseName().isBlank()) {
            req.put("dbName", endpoint.profile().databaseName());
        }
        req.put("collectionName", request.collectionName());
        req.put("data", List.of(request.vector()));
        req.put("limit", request.effectiveTopK());
        req.put("outputFields", List.of("*"));
        if (request.filter() != null && request.filter().get("expr") != null) {
            req.put("filter", String.valueOf(request.filter().get("expr")));
        }

        JsonNode resp = post(endpoint, "/v2/vectordb/entities/search", req);
        List<VectorSearchHit> hits = new ArrayList<>();
        for (JsonNode item : resp.path("data")) {
            String id = item.path("id").asText();
            double score = item.path("distance").asDouble(item.path("score").asDouble(0.0));
            Map<String, Object> payload = objectMapper.convertValue(item, MAP_TYPE);
            payload.remove("distance");
            hits.add(new VectorSearchHit(id, score, payload, null));
        }
        return hits;
    }

    @Override
    public void closeConnection(String connectionId) {}

    private JsonNode post(ResolvedEndpoint endpoint, String path, Object payload) {
        try {
            String scheme = endpoint.profile().sslEnabled() ? "https" : "http";
            int port = endpoint.effectivePort() > 0 ? endpoint.effectivePort() : 19530;
            String base = endpoint.effectiveHost().startsWith("http")
                    ? endpoint.effectiveHost()
                    : scheme + "://" + endpoint.effectiveHost() + ":" + port;

            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(base + path))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)));

            String token = endpoint.secrets().apiToken();
            if (token == null || token.isBlank()) {
                String user = endpoint.profile().username();
                String pwd = endpoint.secrets().password();
                if (user != null && !user.isBlank()) {
                    token = user + ":" + (pwd == null ? "" : pwd);
                } else if (pwd != null && !pwd.isBlank()) {
                    token = pwd;
                }
            }
            if (token != null && !token.isBlank()) {
                req.header("Authorization", "Bearer " + token);
            }

            HttpResponse<String> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 400) {
                throw new LinkHubException("MILVUS_HTTP_" + resp.statusCode(), resp.body());
            }
            JsonNode tree = objectMapper.readTree(resp.body());
            int code = tree.path("code").asInt(0);
            if (code != 0 && code != 200) {
                throw new LinkHubException("MILVUS_ERR_" + code, tree.path("message").asText("Milvus error"));
            }
            return tree;
        } catch (LinkHubException e) {
            throw e;
        } catch (Exception e) {
            throw new LinkHubException("MILVUS_ERROR", "Milvus request failed: " + e.getMessage(), e);
        }
    }
}
