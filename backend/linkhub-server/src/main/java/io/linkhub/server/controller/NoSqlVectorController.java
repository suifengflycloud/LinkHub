package io.linkhub.server.controller;

import io.linkhub.common.model.ApiResponse;
import io.linkhub.common.model.NoSqlKeyEntry;
import io.linkhub.common.model.VectorCollectionInfo;
import io.linkhub.common.model.VectorSearchHit;
import io.linkhub.common.model.VectorSearchRequest;
import io.linkhub.core.LinkHubWorkspaceService;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class NoSqlVectorController {

    private final LinkHubWorkspaceService workspaceService;

    public NoSqlVectorController(LinkHubWorkspaceService workspaceService) {
        this.workspaceService = workspaceService;
    }

    @GetMapping("/nosql/{connectionId}/keys")
    public ApiResponse<List<NoSqlKeyEntry>> scanKeys(
            @PathVariable String connectionId,
            @RequestParam(defaultValue = "*") String pattern,
            @RequestParam(defaultValue = "200") int limit
    ) {
        return ApiResponse.ok(workspaceService.scanNoSqlKeys(connectionId, pattern, limit));
    }

    @GetMapping("/nosql/{connectionId}/key")
    public ApiResponse<NoSqlKeyEntry> getKey(
            @PathVariable String connectionId,
            @RequestParam String key
    ) {
        return ApiResponse.ok(workspaceService.getNoSqlKeyDetail(connectionId, key));
    }

    @PostMapping("/nosql/{connectionId}/key")
    public ApiResponse<Void> setKey(
            @PathVariable String connectionId,
            @RequestBody Map<String, Object> body
    ) {
        String key = String.valueOf(body.get("key"));
        String val = String.valueOf(body.getOrDefault("value", ""));
        Long ttl = body.get("ttlSeconds") instanceof Number n ? n.longValue() : null;
        workspaceService.setNoSqlKeyValue(connectionId, key, val, ttl);
        return ApiResponse.ok(null, "Key saved");
    }

    @DeleteMapping("/nosql/{connectionId}/key")
    public ApiResponse<Map<String, Boolean>> deleteKey(
            @PathVariable String connectionId,
            @RequestParam String key
    ) {
        return ApiResponse.ok(Map.of("deleted", workspaceService.deleteNoSqlKey(connectionId, key)));
    }

    @PostMapping("/nosql/{connectionId}/command")
    public ApiResponse<Map<String, String>> execCommand(
            @PathVariable String connectionId,
            @RequestBody Map<String, String> body
    ) {
        return ApiResponse.ok(Map.of("output", workspaceService.executeNoSqlCommand(connectionId, body.get("command"))));
    }

    @GetMapping("/nosql/{connectionId}/info")
    public ApiResponse<Map<String, String>> getInfo(@PathVariable String connectionId) {
        return ApiResponse.ok(workspaceService.getNoSqlServerInfo(connectionId));
    }

    @GetMapping("/vector/{connectionId}/collections")
    public ApiResponse<List<VectorCollectionInfo>> listCollections(@PathVariable String connectionId) {
        return ApiResponse.ok(workspaceService.listVectorCollections(connectionId));
    }

    @PostMapping("/vector/search")
    public ApiResponse<List<VectorSearchHit>> vectorSearch(@RequestBody VectorSearchRequest request) {
        return ApiResponse.ok(workspaceService.searchVectors(request));
    }
}
