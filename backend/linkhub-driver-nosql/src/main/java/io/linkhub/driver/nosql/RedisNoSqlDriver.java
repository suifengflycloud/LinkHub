package io.linkhub.driver.nosql;

import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.LettuceFutures;
import io.lettuce.core.MapScanCursor;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.RedisURI;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ValueScanCursor;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.async.RedisAsyncCommands;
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
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * Non-blocking Lettuce-backed Redis / Valkey driver.
 * Uses cursor-based SCAN/HSCAN/SSCAN with async pipelining to stay fast and safe on production Redis instances.
 */
@Component
public class RedisNoSqlDriver implements NoSqlDriver {

    private static final Set<String> READ_ONLY_COMMANDS = Set.of(
            "PING", "INFO", "DBSIZE", "TIME", "EXISTS", "TYPE", "TTL", "PTTL",
            "GET", "MGET", "STRLEN", "GETRANGE",
            "HGET", "HMGET", "HKEYS", "HLEN", "HSCAN", "HEXISTS", "HGETALL",
            "LRANGE", "LLEN", "LINDEX",
            "SMEMBERS", "SCARD", "SISMEMBER", "SSCAN",
            "ZRANGE", "ZREVRANGE", "ZCARD", "ZSCORE", "ZRANK", "ZSCAN",
            "SCAN", "MEMORY"
    );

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
        StatefulRedisConnection<String, String> conn = getConnection(endpoint);
        RedisCommands<String, String> cmd = conn.sync();
        RedisAsyncCommands<String, String> async = conn.async();

        List<String> keys = new ArrayList<>();
        ScanArgs args = ScanArgs.Builder.matches(match).limit(Math.min(200, safeLimit));
        KeyScanCursor<String> cursor = cmd.scan(args);

        while (true) {
            for (String key : cursor.getKeys()) {
                if (keys.size() >= safeLimit) break;
                keys.add(key);
            }
            if (cursor.isFinished() || keys.size() >= safeLimit) break;
            cursor = cmd.scan(cursor, args);
        }

        if (keys.isEmpty()) {
            return List.of();
        }

        // Pipeline TYPE and TTL asynchronously to avoid 2*N sequential round-trips
        List<RedisFuture<String>> typeFutures = new ArrayList<>(keys.size());
        List<RedisFuture<Long>> ttlFutures = new ArrayList<>(keys.size());
        List<RedisFuture<?>> allFutures = new ArrayList<>(keys.size() * 2);
        for (String key : keys) {
            RedisFuture<String> tf = async.type(key);
            RedisFuture<Long> lf = async.ttl(key);
            typeFutures.add(tf);
            ttlFutures.add(lf);
            allFutures.add(tf);
            allFutures.add(lf);
        }
        LettuceFutures.awaitAll(10, TimeUnit.SECONDS, allFutures.toArray(new RedisFuture<?>[0]));

        List<NoSqlKeyEntry> result = new ArrayList<>(keys.size());
        for (int i = 0; i < keys.size(); i++) {
            String type = "unknown";
            long ttl = -1L;
            try { type = typeFutures.get(i).get(); } catch (Exception ignored) {}
            try { ttl = ttlFutures.get(i).get(); } catch (Exception ignored) {}
            result.add(new NoSqlKeyEntry(keys.get(i), type, ttl, null, null));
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
            case "hash" -> {
                MapScanCursor<String, String> scan = cmd.hscan(key, ScanArgs.Builder.limit(200));
                Map<String, String> map = new LinkedHashMap<>();
                for (Map.Entry<String, String> e : scan.getMap().entrySet()) {
                    if (map.size() >= 200) break;
                    map.put(e.getKey(), e.getValue());
                }
                yield map;
            }
            case "list" -> cmd.lrange(key, 0, 199);
            case "set" -> {
                ValueScanCursor<String> scan = cmd.sscan(key, ScanArgs.Builder.limit(200));
                List<String> members = scan.getValues();
                yield members.size() > 200 ? members.subList(0, 200) : members;
            }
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
        List<String> parts = parseCommandTokens(commandLine.trim());
        if (parts.isEmpty()) return "";
        String op = parts.getFirst().toUpperCase(Locale.ROOT);
        if (endpoint.profile().readOnly() && !READ_ONLY_COMMANDS.contains(op)) {
            throw new LinkHubException("READ_ONLY_BLOCKED",
                    "Redis command '" + op + "' is blocked while Read-Only mode is active.");
        }
        RedisCommands<String, String> cmd = getCommands(endpoint);
        try {
            CommandType type = CommandType.valueOf(op);
            CommandArgs<String, String> args = new CommandArgs<>(StringCodec.UTF8);
            for (int i = 1; i < parts.size(); i++) {
                args.add(parts.get(i));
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
        connections.entrySet().removeIf(entry -> {
            if (entry.getKey().startsWith(connectionId + "::")) {
                entry.getValue().close();
                return true;
            }
            return false;
        });
    }

    @PreDestroy
    public void shutdown() {
        connections.values().forEach(CachedRedis::close);
        connections.clear();
    }

    private RedisCommands<String, String> getCommands(ResolvedEndpoint endpoint) {
        return getConnection(endpoint).sync();
    }

    private StatefulRedisConnection<String, String> getConnection(ResolvedEndpoint endpoint) {
        String cacheKey = endpoint.profile().id() + "::" + endpoint.effectiveHost() + ":" + endpoint.effectivePort();
        CachedRedis cached = connections.compute(cacheKey, (id, existing) -> {
            if (existing != null && existing.connection().isOpen()) {
                return existing;
            }
            if (existing != null) existing.close();
            RedisClient client = RedisClient.create(buildUri(endpoint));
            try {
                return new CachedRedis(client, client.connect());
            } catch (Exception e) {
                try { client.shutdown(); } catch (Exception ignored) {}
                throw e;
            }
        });
        return cached.connection();
    }

    private List<String> parseCommandTokens(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else if (c == '\\' && i + 1 < input.length()) {
                    cur.append(input.charAt(++i));
                } else {
                    cur.append(c);
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (Character.isWhitespace(c)) {
                if (!cur.isEmpty()) {
                    tokens.add(cur.toString());
                    cur.setLength(0);
                }
            } else {
                cur.append(c);
            }
        }
        if (!cur.isEmpty()) tokens.add(cur.toString());
        return tokens;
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
