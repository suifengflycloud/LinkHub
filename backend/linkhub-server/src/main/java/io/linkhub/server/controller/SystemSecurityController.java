package io.linkhub.server.controller;

import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.model.ApiResponse;
import io.linkhub.common.model.AuditLogEntry;
import io.linkhub.common.model.GlobalSearchHit;
import io.linkhub.common.model.VaultStatus;
import io.linkhub.security.IpcSessionTokenService;
import io.linkhub.storage.AuditLogRepository;
import io.linkhub.storage.GlobalSearchRepository;
import io.linkhub.storage.VaultManager;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class SystemSecurityController {

    private final IpcSessionTokenService tokenService;
    private final VaultManager vaultManager;
    private final AuditLogRepository auditLogRepository;
    private final GlobalSearchRepository searchRepository;

    public SystemSecurityController(
            IpcSessionTokenService tokenService,
            VaultManager vaultManager,
            AuditLogRepository auditLogRepository,
            GlobalSearchRepository searchRepository
    ) {
        this.tokenService = tokenService;
        this.vaultManager = vaultManager;
        this.auditLogRepository = auditLogRepository;
        this.searchRepository = searchRepository;
    }

    @GetMapping("/system/health")
    public ApiResponse<Map<String, Object>> health() {
        Runtime rt = Runtime.getRuntime();
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        long maxMb = rt.maxMemory() / (1024 * 1024);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "UP");
        payload.put("engine", "LinkHub Core Java 21 (Virtual Threads)");
        payload.put("javaVersion", System.getProperty("java.version"));
        payload.put("heapUsedMb", usedMb);
        payload.put("heapMaxMb", maxMb);
        payload.put("uptimeMs", ManagementFactory.getRuntimeMXBean().getUptime());
        payload.put("vault", vaultManager.getStatus());
        return ApiResponse.ok(payload);
    }

    /**
     * Only active when LINKHUB_DEV_MODE=true for browser-based local dev preview.
     * In Tauri desktop production mode, devMode is false and the session token is passed solely over Rust IPC.
     */
    @GetMapping("/system/dev-bootstrap")
    public ApiResponse<Map<String, Object>> devBootstrap() {
        if (!tokenService.isDevMode()) {
            return ApiResponse.error("DEV_MODE_DISABLED", "Bootstrap disabled in desktop production mode");
        }
        return ApiResponse.ok(Map.of(
                "token", tokenService.getSessionTokenForDevBootstrap(),
                "devMode", true
        ));
    }

    @GetMapping("/system/drivers")
    public ApiResponse<List<Map<String, Object>>> listSupportedTypes() {
        List<Map<String, Object>> list = Arrays.stream(DataSourceType.values())
                .map(t -> Map.<String, Object>of(
                        "type", t.name(),
                        "category", t.getCategory().name(),
                        "displayName", t.getDisplayName(),
                        "defaultPort", t.getDefaultPort()
                ))
                .toList();
        return ApiResponse.ok(list);
    }

    @GetMapping("/vault/status")
    public ApiResponse<VaultStatus> vaultStatus() {
        return ApiResponse.ok(vaultManager.getStatus());
    }

    @PostMapping("/vault/lock")
    public ApiResponse<VaultStatus> lockVault() {
        return ApiResponse.ok(vaultManager.lock(), "Credential vault locked and keys wiped from memory");
    }

    @PostMapping("/vault/unlock")
    public ApiResponse<VaultStatus> unlockVault(@RequestBody(required = false) Map<String, String> body) {
        String pass = body == null ? null : body.get("passphrase");
        return ApiResponse.ok(vaultManager.unlock(pass == null ? null : pass.toCharArray()), "Credential vault unlocked");
    }

    @PostMapping("/vault/passphrase")
    public ApiResponse<VaultStatus> setPassphrase(@RequestBody Map<String, Object> body) {
        Object rawPass = body == null ? null : body.get("passphrase");
        String pass = rawPass instanceof String s ? s : "";
        int autoLock = (body != null && body.get("autoLockMinutes") instanceof Number n) ? n.intValue() : 30;
        return ApiResponse.ok(vaultManager.setMasterPassphrase(pass.toCharArray(), autoLock),
                "Master passphrase enabled with Argon2id + AES-256-GCM");
    }

    @GetMapping("/audit")
    public ApiResponse<Map<String, Object>> listAuditLogs(@RequestParam(defaultValue = "100") int limit) {
        List<AuditLogEntry> logs = auditLogRepository.findRecent(limit);
        boolean intact = auditLogRepository.verifyChainIntegrity();
        return ApiResponse.ok(Map.of(
                "chainIntact", intact,
                "entries", logs
        ));
    }

    @GetMapping("/search")
    public ApiResponse<List<GlobalSearchHit>> globalSearch(
            @RequestParam("q") String query,
            @RequestParam(defaultValue = "10") int limit
    ) {
        return ApiResponse.ok(searchRepository.search(query, limit));
    }
}
