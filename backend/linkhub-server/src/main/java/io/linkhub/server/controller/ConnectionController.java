package io.linkhub.server.controller;

import io.linkhub.common.model.ApiResponse;
import io.linkhub.common.model.ConnectionProfile;
import io.linkhub.common.model.ConnectionSaveRequest;
import io.linkhub.common.model.ConnectionTestResult;
import io.linkhub.core.LinkHubWorkspaceService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/connections")
public class ConnectionController {

    private final LinkHubWorkspaceService workspaceService;

    public ConnectionController(LinkHubWorkspaceService workspaceService) {
        this.workspaceService = workspaceService;
    }

    @GetMapping
    public ApiResponse<List<ConnectionProfile>> list() {
        return ApiResponse.ok(workspaceService.listConnections());
    }

    @PostMapping
    public ApiResponse<ConnectionProfile> save(@Valid @RequestBody ConnectionSaveRequest request) {
        return ApiResponse.ok(workspaceService.saveConnection(request), "Connection saved");
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable String id) {
        workspaceService.deleteConnection(id);
        return ApiResponse.ok(null, "Connection deleted");
    }

    @PatchMapping("/{id}/read-only")
    public ApiResponse<ConnectionProfile> toggleReadOnly(
            @PathVariable String id,
            @RequestBody Map<String, Boolean> body
    ) {
        boolean readOnly = Boolean.TRUE.equals(body.get("readOnly"));
        return ApiResponse.ok(workspaceService.toggleReadOnly(id, readOnly));
    }

    @PostMapping("/test")
    public ApiResponse<ConnectionTestResult> testTransient(@Valid @RequestBody ConnectionSaveRequest request) {
        return ApiResponse.ok(workspaceService.testConnection(request));
    }

    @PostMapping("/{id}/test")
    public ApiResponse<ConnectionTestResult> testSaved(@PathVariable String id) {
        return ApiResponse.ok(workspaceService.testSavedConnection(id));
    }
}
