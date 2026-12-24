package io.linkhub.driver.nosql;

import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.codec.StringCodec;
import io.lettuce.core.output.ArrayOutput;
import io.lettuce.core.protocol.CommandArgs;
import io.lettuce.core.protocol.CommandType;
import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.model.ConnectionTestResult;
import io.linkhub.common.model.NoSqlKeyEntry;
import io.linkhub.spi.NoSqlDriver;
import io.linkhub.spi.ResolvedEndpoint;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Non-blocking Lettuce-backed Redis / Valkey driver.
 * Uses cursor-based SCAN instead of KEYS * to stay safe on production Redis instances.
 */
@Component
public class RedisNoSqlDriver implements NoSqlDriver {

    private record CachedRedis(RedisClient client, StatefulRedisConnection<String, String> connection) {
        void close() {
            try { connection.close(); } catch (Exception ignored) {}
            try { client.shutdown(); } catch (Exception ignored) {}
        }
    }

    private final ConcurrentHashMap<String, CachedRedis> connections = new ConcurrentHashMap<>();

    @Override
    public Set<DataSourceType> supportedTypes() {
        return Set.of(DataSourceType.REDIS);
    }

    @Override
    public ConnectionTestResult testConnection(ResolvedEndpoint endpoint) {
        long start = System.currentTimeMillis();
        RedisClient client = RedisClient.create(buildUri(endpoint));
        try (StatefulRedisConnection<String, String> conn = client.connect()) {
            String pong = conn.sync().ping();
            String info = conn.sync().info("server");
            String version = extractInfoField(info, "redis_version");
            long latency = System.currentTimeMillis() - start;
            return new ConnectionTestResult(
                    "PONG".equalsIgnoreCase(pong),
                    latency,
                    "Redis " + (version != null ? version : "Server"),
                    null,
                    "PONG received in " + latency + "ms",
                    Map.of("reply", pong)
            );
        } catch (Exception e) {
            return new ConnectionTestResult(false, System.currentTimeMillis() - start, null, null, e.getMessage(), Map.of());
        } finally {
            client.shutdown();
        }
    }

    @Override
    public List<NoSqlKeyEntry> scanKeys(ResolvedEndpoint endpoint, String pattern, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 2000));
        String match = (pattern == null || pattern.isBlank()) ? "*" : pattern.trim();
        RedisCommands<String, String> cmd = getCommands(endpoint);
        List<NoSqlKeyEntry> result = new ArrayList<>();
        ScanArgs args = ScanArgs.Builder.matches(match).limit(Math.min(200, safeLimit));
        KeyScanCursor<String> cursor = cmd.scan(args);

        while (true) {
            for (String key : cursor.getKeys()) {
                if (result.size() >= safeLimit) break;
                String type = cmd.type(key);
                long ttl = cmd.ttl(key);
                result.add(new NoSqlKeyEntry(key, type, ttl, null, null));
            }
            if (cursor.isFinished() || result.size() >= safeLimit) break;
            cursor = cmd.scan(cursor, args);
        }
        return result;
    }

    @Override
    public NoSqlKeyEntry getKeyDetail(ResolvedEndpoint endpoint, String key) {
        RedisCommands<String, String> cmd = getCommands(endpoint);
        String type = cmd.type(key);
        long ttl = cmd.ttl(key);
        Long memory = null;
        try {
            memory = cmd.memoryUsage(key);
        } catch (Exception ignored) {}

        Object value = switch (type.toLowerCase(Locale.ROOT)) {
            case "string" -> cmd.get(key);
            case "hash" -> cmd.hgetall(key);
            case "list" -> cmd.lrange(key, 0, 199);
            case "set" -> cmd.smembers(key);
            case "zset" -> cmd.zrangeWithScores(key, 0, 199).stream()
                    .map(sv -> Map.of("member", sv.getValue(), "score", sv.getScore()))
                    .toList();
            default -> "(unsupported or empty type: " + type + ")";
        };
        return new NoSqlKeyEntry(key, type, ttl, memory, value);
    }

    @Override
    public void setKeyValue(ResolvedEndpoint endpoint, String key, String value, Long ttlSeconds) {
        RedisCommands<String, String> cmd = getCommands(endpoint);
        if (ttlSeconds != null && ttlSeconds > 0) {
            cmd.setex(key, ttlSeconds, value);
        } else {
            cmd.set(key, value);
        }
    }

    @Override
    public boolean deleteKey(ResolvedEndpoint endpoint, String key) {
        return getCommands(endpoint).del(key) > 0;
    }

    @Override
    public String executeCommand(ResolvedEndpoint endpoint, String commandLine) {
        if (commandLine == null || commandLine.isBlank()) return "";
        String[] parts = commandLine.trim().split("\\s+");
        String op = parts[0].toUpperCase(Locale.ROOT);
        RedisCommands<String, String> cmd = getCommands(endpoint);
        try {
            CommandType type = CommandType.valueOf(op);
            CommandArgs<String, String> args = new CommandArgs<>(StringCodec.UTF8);
            for (int i = 1; i < parts.length; i++) {
                args.add(parts[i]);
            }
            Object res = cmd.dispatch(type, new ArrayOutput<>(StringCodec.UTF8), args);
            return String.valueOf(res);
        } catch (IllegalArgumentException e) {
            throw new LinkHubException("REDIS_CMD_ERROR", "Unsupported Redis command: " + op);
        } catch (Exception e) {
            throw new LinkHubException("REDIS_EXEC_ERROR", e.getMessage(), e);
        }
    }

    @Override
    public Map<String, String> getServerInfo(ResolvedEndpoint endpoint) {
        String raw = getCommands(endpoint).info();
        Map<String, String> info = new LinkedHashMap<>();
        for (String line : raw.split("\r?\n")) {
            if (line.isBlank() || line.startsWith("#")) continue;
            int idx = line.indexOf(':');
            if (idx > 0) {
                info.put(line.substring(0, idx), line.substring(idx + 1));
            }
        }
        return info;
    }

    @Override
    public void closeConnection(String connectionId) {
        CachedRedis removed = connections.remove(connectionId);
        if (removed != null) {
            removed.close();
        }
    }

    @PreDestroy
    public void shutdown() {
        connections.values().forEach(CachedRedis::close);
        connections.clear();
    }

    private RedisCommands<String, String> getCommands(ResolvedEndpoint endpoint) {
        CachedRedis cached = connections.compute(endpoint.profile().id(), (id, existing) -> {
            if (existing != null && existing.connection().isOpen()) {
                return existing;
            }
            if (existing != null) existing.close();
            RedisClient client = RedisClient.create(buildUri(endpoint));
            return new CachedRedis(client, client.connect());
        });
        return cached.connection().sync();
    }

    private RedisURI buildUri(ResolvedEndpoint endpoint) {
        RedisURI.Builder builder = RedisURI.builder()
                .withHost(endpoint.effectiveHost())
                .withPort(endpoint.effectivePort() > 0 ? endpoint.effectivePort() : 6379)
                .withTimeout(Duration.ofSeconds(8))
                .withSsl(endpoint.profile().sslEnabled());

        String dbStr = endpoint.profile().databaseName();
        if (dbStr != null && !dbStr.isBlank()) {
            try {
                builder.withDatabase(Integer.parseInt(dbStr.trim()));
            } catch (NumberFormatException ignored) {}
        }

        String pwd = endpoint.secrets().password();
        String user = endpoint.profile().username();
        if (pwd != null && !pwd.isBlank()) {
            if (user != null && !user.isBlank()) {
                builder.withAuthentication(user, pwd.toCharArray());
            } else {
                builder.withPassword(pwd.toCharArray());
            }
        }
        return builder.build();
    }

    private String extractInfoField(String info, String key) {
        if (info == null) return null;
        for (String line : info.split("\r?\n")) {
            if (line.startsWith(key + ":")) {
                return line.substring(key.length() + 1).trim();
            }
        }
        return null;
    }
}
