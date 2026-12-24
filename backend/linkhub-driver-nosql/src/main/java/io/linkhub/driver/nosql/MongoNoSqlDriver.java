package io.linkhub.driver.nosql;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.model.ConnectionProfile;
import io.linkhub.common.model.ConnectionTestResult;
import io.linkhub.common.model.NoSqlKeyEntry;
import io.linkhub.spi.NoSqlDriver;
import io.linkhub.spi.ResolvedEndpoint;
import jakarta.annotation.PreDestroy;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Component;

/**
 * MongoDB driver supporting collection browsing, JSON document inspection/insert/delete,
 * and arbitrary database commands & aggregation pipelines.
 */
@Component
public class MongoNoSqlDriver implements NoSqlDriver {

    private final ConcurrentHashMap<String, MongoClient> clients = new ConcurrentHashMap<>();

    @Override
    public Set<DataSourceType> supportedTypes() {
        return Set.of(DataSourceType.MONGODB);
    }

    @Override
    public ConnectionTestResult testConnection(ResolvedEndpoint endpoint) {
        long start = System.currentTimeMillis();
        try (MongoClient client = createClient(endpoint)) {
            MongoDatabase db = client.getDatabase(resolveDbName(endpoint.profile()));
            Document buildInfo = db.runCommand(new Document("buildInfo", 1));
            long latency = System.currentTimeMillis() - start;
            String version = buildInfo.getString("version");
            return new ConnectionTestResult(
                    true,
                    latency,
                    "MongoDB " + (version != null ? version : "Server"),
                    null,
                    "Connected to MongoDB in " + latency + "ms",
                    Map.of("database", db.getName(), "version", version != null ? version : "")
            );
        } catch (Exception e) {
            return new ConnectionTestResult(false, System.currentTimeMillis() - start, null, null, e.getMessage(), Map.of());
        }
    }

    @Override
    public List<NoSqlKeyEntry> scanKeys(ResolvedEndpoint endpoint, String pattern, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        String filter = (pattern == null || pattern.isBlank() || "*".equals(pattern.trim()))
                ? ""
                : pattern.trim().replace("*", "").toLowerCase(Locale.ROOT);
        MongoDatabase db = getClient(endpoint).getDatabase(resolveDbName(endpoint.profile()));
        List<NoSqlKeyEntry> result = new ArrayList<>();
        for (String name : db.listCollectionNames()) {
            if (!filter.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(filter)) continue;
            long approxCount = 0;
            try {
                approxCount = db.getCollection(name).estimatedDocumentCount();
            } catch (Exception ignored) {}
            result.add(new NoSqlKeyEntry(name, "collection", approxCount, null, null));
            if (result.size() >= safeLimit) break;
        }
        return result;
    }

    @Override
    public NoSqlKeyEntry getKeyDetail(ResolvedEndpoint endpoint, String collectionName) {
        MongoDatabase db = getClient(endpoint).getDatabase(resolveDbName(endpoint.profile()));
        MongoCollection<Document> col = db.getCollection(collectionName);
        long count = col.estimatedDocumentCount();
        List<Map<String, Object>> docs = new ArrayList<>();
        for (Document doc : col.find().limit(50)) {
            docs.add(Document.parse(doc.toJson()));
        }
        return new NoSqlKeyEntry(collectionName, "collection", count, null, docs);
    }

    @Override
    public void setKeyValue(ResolvedEndpoint endpoint, String collectionName, String jsonValue, Long ttlSeconds) {
        try {
            MongoDatabase db = getClient(endpoint).getDatabase(resolveDbName(endpoint.profile()));
            Document doc = Document.parse(jsonValue);
            db.getCollection(collectionName).insertOne(doc);
        } catch (Exception e) {
            throw new LinkHubException("MONGO_INSERT_ERROR", "Failed to insert MongoDB document: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean deleteKey(ResolvedEndpoint endpoint, String key) {
        MongoDatabase db = getClient(endpoint).getDatabase(resolveDbName(endpoint.profile()));
        if (key.contains("::")) {
            String[] parts = key.split("::", 2);
            String colName = parts[0];
            String id = parts[1];
            Object filterId = ObjectId.isValid(id) ? new ObjectId(id) : id;
            return db.getCollection(colName).deleteOne(new Document("_id", filterId)).getDeletedCount() > 0;
        }
        db.getCollection(key).drop();
        return true;
    }

    private static final Set<String> READ_ONLY_MONGO_COMMANDS = Set.of(
            "ping", "buildinfo", "serverstatus", "listcollections", "collstats",
            "dbstats", "count", "distinct", "find", "explain", "whatsmyuri",
            "hostinfo", "listindexes", "connectionstatus", "hello", "ismaster"
    );

    @Override
    public String executeCommand(ResolvedEndpoint endpoint, String commandJson) {
        if (commandJson == null || commandJson.isBlank()) return "{}";
        try {
            Document cmd = Document.parse(commandJson.trim());
            if (endpoint.profile().readOnly()) {
                String primaryCmd = cmd.keySet().stream().findFirst().orElse("").toLowerCase(Locale.ROOT);
                if (!READ_ONLY_MONGO_COMMANDS.contains(primaryCmd)) {
                    throw new LinkHubException("READ_ONLY_BLOCKED",
                            "MongoDB command '" + primaryCmd + "' is blocked while Read-Only mode is active.");
                }
            }
            MongoDatabase db = getClient(endpoint).getDatabase(resolveDbName(endpoint.profile()));
            Document result = db.runCommand(cmd);
            return result.toJson();
        } catch (LinkHubException e) {
            throw e;
        } catch (Exception e) {
            throw new LinkHubException("MONGO_CMD_ERROR", "MongoDB command failed: " + e.getMessage(), e);
        }
    }

    @Override
    public Map<String, String> getServerInfo(ResolvedEndpoint endpoint) {
        MongoDatabase db = getClient(endpoint).getDatabase(resolveDbName(endpoint.profile()));
        Document info = db.runCommand(new Document("buildInfo", 1));
        Map<String, String> map = new LinkedHashMap<>();
        info.forEach((k, v) -> map.put(k, String.valueOf(v)));
        return map;
    }

    @Override
    public void closeConnection(String connectionId) {
        clients.entrySet().removeIf(entry -> {
            if (entry.getKey().startsWith(connectionId + "::")) {
                try { entry.getValue().close(); } catch (Exception ignored) {}
                return true;
            }
            return false;
        });
    }

    @PreDestroy
    public void shutdown() {
        clients.values().forEach(c -> {
            try { c.close(); } catch (Exception ignored) {}
        });
        clients.clear();
    }

    private MongoClient getClient(ResolvedEndpoint endpoint) {
        String cacheKey = endpoint.profile().id() + "::" + endpoint.effectiveHost() + ":" + endpoint.effectivePort();
        return clients.computeIfAbsent(cacheKey, id -> createClient(endpoint));
    }

    private MongoClient createClient(ResolvedEndpoint endpoint) {
        ConnectionProfile p = endpoint.profile();
        int port = endpoint.effectivePort() > 0 ? endpoint.effectivePort() : 27017;
        String db = resolveDbName(p);
        String authSource = (p.extraOptions() != null && p.extraOptions().get("authSource") != null && !p.extraOptions().get("authSource").isBlank())
                ? p.extraOptions().get("authSource")
                : "admin";

        StringBuilder uri = new StringBuilder("mongodb://");
        if (p.username() != null && !p.username().isBlank()) {
            uri.append(encode(p.username()));
            if (endpoint.secrets().password() != null && !endpoint.secrets().password().isEmpty()) {
                uri.append(":").append(encode(endpoint.secrets().password()));
            }
            uri.append("@");
        }
        uri.append(endpoint.effectiveHost()).append(":").append(port).append("/").append(db);
        List<String> params = new ArrayList<>();
        if (p.username() != null && !p.username().isBlank()) {
            params.add("authSource=" + encode(authSource));
        }
        if (p.sslEnabled()) {
            params.add("tls=true");
        }
        if (!params.isEmpty()) {
            uri.append("?").append(String.join("&", params));
        }

        MongoClientSettings settings = MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString(uri.toString()))
                .applyToClusterSettings(b -> b.serverSelectionTimeout(8, TimeUnit.SECONDS))
                .applyToSocketSettings(b -> b.connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS))
                .build();
        return MongoClients.create(settings);
    }

    private String resolveDbName(ConnectionProfile p) {
        return (p.databaseName() == null || p.databaseName().isBlank()) ? "admin" : p.databaseName().trim();
    }

    private String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
