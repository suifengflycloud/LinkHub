package io.linkhub.security;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Manages the per-process 256-bit local IPC session token shared exclusively
 * between the Tauri desktop host (or dev launcher) and the Java core engine.
 */
@Service
public class IpcSessionTokenService {

    private static final Logger log = LoggerFactory.getLogger(IpcSessionTokenService.class);
    private final String sessionToken;
    private final boolean devMode;

    public IpcSessionTokenService(
            @Value("${linkhub.security.session-token:}") String configuredToken,
            @Value("${linkhub.security.dev-mode:false}") boolean devMode
    ) {
        this.devMode = devMode;
        if (configuredToken != null && !configuredToken.isBlank()) {
            this.sessionToken = configuredToken.trim();
        } else {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            this.sessionToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        }
        log.info("LinkHub local IPC authentication initialized (devMode={}, tokenLength={})",
                devMode, this.sessionToken.length());
    }

    public boolean verify(String candidate) {
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                this.sessionToken.getBytes(StandardCharsets.UTF_8),
                candidate.trim().getBytes(StandardCharsets.UTF_8)
        );
    }

    public boolean isDevMode() {
        return devMode;
    }

    public String getSessionTokenForDevBootstrap() {
        return devMode ? sessionToken : null;
    }
}
