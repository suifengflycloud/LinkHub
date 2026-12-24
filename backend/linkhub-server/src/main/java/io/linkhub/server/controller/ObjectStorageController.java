package io.linkhub.server.controller;

import io.linkhub.common.model.ApiResponse;
import io.linkhub.common.model.ObjectBucketInfo;
import io.linkhub.common.model.ObjectListResult;
import io.linkhub.common.model.PresignedUrlResult;
import io.linkhub.core.LinkHubWorkspaceService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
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
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/storage")
public class ObjectStorageController {

    private final LinkHubWorkspaceService workspaceService;

    public ObjectStorageController(LinkHubWorkspaceService workspaceService) {
        this.workspaceService = workspaceService;
    }

    @GetMapping("/{connectionId}/buckets")
    public ApiResponse<List<ObjectBucketInfo>> listBuckets(@PathVariable String connectionId) {
        return ApiResponse.ok(workspaceService.listObjectBuckets(connectionId));
    }

    @PostMapping("/{connectionId}/buckets")
    public ApiResponse<Void> createBucket(
            @PathVariable String connectionId,
            @RequestBody Map<String, String> body
    ) {
        workspaceService.createObjectBucket(connectionId, body.get("bucket"));
        return ApiResponse.ok(null, "Bucket created");
    }

    @GetMapping("/{connectionId}/objects")
    public ApiResponse<ObjectListResult> listObjects(
            @PathVariable String connectionId,
            @RequestParam String bucket,
            @RequestParam(defaultValue = "") String prefix,
            @RequestParam(required = false) String continuationToken,
            @RequestParam(defaultValue = "200") int maxKeys
    ) {
        return ApiResponse.ok(workspaceService.listObjects(connectionId, bucket, prefix, continuationToken, maxKeys));
    }

    @GetMapping("/{connectionId}/object/preview")
    public ApiResponse<Map<String, Object>> previewObject(
            @PathVariable String connectionId,
            @RequestParam String bucket,
            @RequestParam String key
    ) {
        byte[] bytes = workspaceService.getObjectBytes(connectionId, bucket, key);
        String rasterMime = resolveSafeRasterImageMime(key);
        if (rasterMime != null) {
            return ApiResponse.ok(Map.of(
                    "bucket", bucket,
                    "key", key,
                    "kind", "image",
                    "mimeType", rasterMime,
                    "size", bytes.length,
                    "base64", Base64.getEncoder().encodeToString(bytes)
            ));
        }
        return ApiResponse.ok(Map.of(
                "bucket", bucket,
                "key", key,
                "kind", "text",
                "size", bytes.length,
                "content", new String(bytes, StandardCharsets.UTF_8)
        ));
    }

    @PostMapping("/{connectionId}/object/text")
    public ApiResponse<Void> saveTextObject(
            @PathVariable String connectionId,
            @RequestBody Map<String, String> body
    ) {
        String bucket = body.get("bucket");
        String key = body.get("key");
        String content = body.getOrDefault("content", "");
        String contentType = body.getOrDefault("contentType", "text/plain; charset=utf-8");
        workspaceService.putObjectBytes(connectionId, bucket, key, content.getBytes(StandardCharsets.UTF_8), contentType);
        return ApiResponse.ok(null, "Object saved");
    }

    @PostMapping("/{connectionId}/object/upload")
    public ApiResponse<Map<String, Object>> uploadFile(
            @PathVariable String connectionId,
            @RequestParam String bucket,
            @RequestParam String key,
            @RequestParam("file") MultipartFile file
    ) throws IOException {
        byte[] bytes = file.getBytes();
        workspaceService.putObjectBytes(connectionId, bucket, key, bytes, file.getContentType());
        return ApiResponse.ok(Map.of("bucket", bucket, "key", key, "size", bytes.length), "Uploaded successfully");
    }

    @DeleteMapping("/{connectionId}/object")
    public ApiResponse<Void> deleteObject(
            @PathVariable String connectionId,
            @RequestParam String bucket,
            @RequestParam String key
    ) {
        workspaceService.deleteObject(connectionId, bucket, key);
        return ApiResponse.ok(null, "Object deleted");
    }

    @GetMapping("/{connectionId}/object/presign")
    public ApiResponse<PresignedUrlResult> presign(
            @PathVariable String connectionId,
            @RequestParam String bucket,
            @RequestParam String key,
            @RequestParam(defaultValue = "900") int expiresInSeconds
    ) {
        return ApiResponse.ok(workspaceService.generateObjectPresignedUrl(connectionId, bucket, key, expiresInSeconds));
    }

    private String resolveSafeRasterImageMime(String key) {
        String lower = key.toLowerCase();
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        return null;
    }
}
