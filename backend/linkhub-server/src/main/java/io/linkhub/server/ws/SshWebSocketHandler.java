package io.linkhub.server.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.linkhub.core.DriverRegistry;
import io.linkhub.core.EndpointResolver;
import io.linkhub.security.IpcSessionTokenService;
import io.linkhub.spi.ResolvedEndpoint;
import io.linkhub.spi.SshDriver;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Interactive SSH PTY bridge over WebSocket powered by Java 21 virtual threads.
 * Protocol messages (JSON):
 * - Client -> Server: {"type":"input","data":"ls\n"} or {"type":"resize","cols":120,"rows":36}
 * - Server -> Client: {"type":"output","data":"..."} or {"type":"error","message":"..."}
 */
@Component
public class SshWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(SshWebSocketHandler.class);

    private final EndpointResolver endpointResolver;
    private final DriverRegistry driverRegistry;
    private final IpcSessionTokenService tokenService;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<String, SshDriver.SshShellHandle> activeShells = new ConcurrentHashMap<>();

    public SshWebSocketHandler(
            EndpointResolver endpointResolver,
            DriverRegistry driverRegistry,
            IpcSessionTokenService tokenService,
            ObjectMapper objectMapper
    ) {
        this.endpointResolver = endpointResolver;
        this.driverRegistry = driverRegistry;
        this.tokenService = tokenService;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        URI uri = session.getUri();
        if (uri == null) {
            session.close(CloseStatus.BAD_DATA);
            return;
        }
        var params = UriComponentsBuilder.fromUri(uri).build().getQueryParams();
        String token = params.getFirst("token");
        String connectionId = params.getFirst("connectionId");
        int cols = parseInt(params.getFirst("cols"), 120);
        int rows = parseInt(params.getFirst("rows"), 32);

        if (!tokenService.verify(token)) {
            sendJson(session, Map.of("type", "error", "message", "Unauthorized WebSocket token"));
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        if (connectionId == null || connectionId.isBlank()) {
            sendJson(session, Map.of("type", "error", "message", "Missing connectionId"));
            session.close(CloseStatus.BAD_DATA);
            return;
        }

        try {
            ResolvedEndpoint endpoint = endpointResolver.resolveById(connectionId);
            SshDriver.SshShellHandle shell = driverRegistry.getSshDriver().openShell(endpoint, cols, rows);
            activeShells.put(session.getId(), shell);
            sendJson(session, Map.of("type", "connected", "host", endpoint.effectiveHost()));

            Thread.startVirtualThread(() -> pumpStdout(session, shell));
        } catch (Exception e) {
            log.warn("SSH WebSocket connect failed: {}", e.getMessage());
            sendJson(session, Map.of("type", "error", "message", e.getMessage() != null ? e.getMessage() : "SSH connection failed"));
            session.close(CloseStatus.SERVER_ERROR);
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        SshDriver.SshShellHandle shell = activeShells.get(session.getId());
        if (shell == null || !shell.isOpen()) return;

        JsonNode node = objectMapper.readTree(message.getPayload());
        String type = node.path("type").asText();
        switch (type) {
            case "input" -> {
                String data = node.path("data").asText("");
                shell.writeInput(data.getBytes(StandardCharsets.UTF_8));
            }
            case "resize" -> {
                int cols = node.path("cols").asInt(120);
                int rows = node.path("rows").asInt(32);
                shell.resize(cols, rows);
            }
            default -> {}
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        SshDriver.SshShellHandle shell = activeShells.remove(session.getId());
        if (shell != null) {
            try { shell.close(); } catch (IOException ignored) {}
        }
    }

    private void pumpStdout(WebSocketSession session, SshDriver.SshShellHandle shell) {
        char[] buffer = new char[4096];
        try (Reader reader = new InputStreamReader(shell.stdout(), StandardCharsets.UTF_8)) {
            int n;
            while (session.isOpen() && shell.isOpen() && (n = reader.read(buffer)) != -1) {
                String chunk = new String(buffer, 0, n);
                sendJson(session, Map.of("type", "output", "data", chunk));
            }
        } catch (Exception ignored) {
            // Normal termination when channel or socket closes
        } finally {
            SshDriver.SshShellHandle removed = activeShells.remove(session.getId());
            try {
                if (removed != null) {
                    removed.close();
                } else {
                    shell.close();
                }
            } catch (Exception ignored) {}
            try {
                if (session.isOpen()) {
                    sendJson(session, Map.of("type", "closed", "message", "SSH session closed"));
                    session.close(CloseStatus.NORMAL);
                }
            } catch (Exception ignored) {}
        }
    }

    private void sendJson(WebSocketSession session, Map<String, Object> payload) {
        if (!session.isOpen()) return;
        try {
            String json = objectMapper.writeValueAsString(payload);
            synchronized (session) {
                if (session.isOpen()) {
                    session.sendMessage(new TextMessage(json));
                }
            }
        } catch (IOException ignored) {}
    }

    private int parseInt(String raw, int fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try { return Integer.parseInt(raw.trim()); } catch (NumberFormatException e) { return fallback; }
    }
}
