package io.linkhub.server.controller;

import io.linkhub.common.model.ApiResponse;
import io.linkhub.common.model.ServerMetrics;
import io.linkhub.common.model.SshFileEntry;
import io.linkhub.core.LinkHubWorkspaceService;
import java.nio.charset.StandardCharsets;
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
@RequestMapping("/api/v1/ssh")
public class SshController {

    private final LinkHubWorkspaceService workspaceService;

    public SshController(LinkHubWorkspaceService workspaceService) {
        this.workspaceService = workspaceService;
    }

    @GetMapping("/{connectionId}/sftp/list")
    public ApiResponse<List<SshFileEntry>> listDir(
            @PathVariable String connectionId,
            @RequestParam(defaultValue = ".") String path
    ) {
        return ApiResponse.ok(workspaceService.listSftpDirectory(connectionId, path));
    }

    @GetMapping("/{connectionId}/sftp/file")
    public ApiResponse<Map<String, String>> readFile(
            @PathVariable String connectionId,
            @RequestParam String path
    ) {
        byte[] bytes = workspaceService.readSftpFile(connectionId, path);
        return ApiResponse.ok(Map.of(
                "path", path,
                "content", new String(bytes, StandardCharsets.UTF_8)
        ));
    }

    @PostMapping("/{connectionId}/sftp/file")
    public ApiResponse<Void> writeFile(
            @PathVariable String connectionId,
            @RequestBody Map<String, String> body
    ) {
        String path = body.get("path");
        String content = body.getOrDefault("content", "");
        workspaceService.writeSftpFile(connectionId, path, content.getBytes(StandardCharsets.UTF_8));
        return ApiResponse.ok(null, "File saved via SFTP");
    }

    @PostMapping("/{connectionId}/sftp/mkdir")
    public ApiResponse<Void> mkdir(
            @PathVariable String connectionId,
            @RequestBody Map<String, String> body
    ) {
        workspaceService.makeSftpDirectory(connectionId, body.get("path"));
        return ApiResponse.ok(null, "Directory created");
    }

    @DeleteMapping("/{connectionId}/sftp")
    public ApiResponse<Void> delete(
            @PathVariable String connectionId,
            @RequestParam String path,
            @RequestParam(defaultValue = "false") boolean directory
    ) {
        workspaceService.deleteSftpPath(connectionId, path, directory);
        return ApiResponse.ok(null, "Deleted successfully");
    }

    @GetMapping("/{connectionId}/metrics")
    public ApiResponse<ServerMetrics> metrics(@PathVariable String connectionId) {
        return ApiResponse.ok(workspaceService.collectServerMetrics(connectionId));
    }
}
