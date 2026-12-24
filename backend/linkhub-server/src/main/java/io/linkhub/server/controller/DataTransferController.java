package io.linkhub.server.controller;

import io.linkhub.common.model.ApiResponse;
import io.linkhub.common.model.DataImportResult;
import io.linkhub.core.DataTransferService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/v1/transfer")
public class DataTransferController {

    private final DataTransferService dataTransferService;

    public DataTransferController(DataTransferService dataTransferService) {
        this.dataTransferService = dataTransferService;
    }

    @GetMapping("/{connectionId}/export")
    public ResponseEntity<StreamingResponseBody> exportTable(
            @PathVariable String connectionId,
            @RequestParam String tableName,
            @RequestParam(required = false) String database,
            @RequestParam(required = false) String schema,
            @RequestParam(defaultValue = "csv") String format,
            @RequestParam(defaultValue = "50000") int maxRows,
            @RequestParam(defaultValue = "true") boolean maskSensitiveData
    ) {
        String fmt = format.toLowerCase(Locale.ROOT);
        String ext = switch (fmt) {
            case "json" -> "json";
            case "sql" -> "sql";
            default -> "csv";
        };
        MediaType mediaType = switch (fmt) {
            case "json" -> MediaType.APPLICATION_JSON;
            case "sql" -> MediaType.TEXT_PLAIN;
            default -> MediaType.parseMediaType("text/csv; charset=utf-8");
        };

        String safeFileName = sanitizeExportFilename(tableName) + "." + ext;
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(safeFileName, StandardCharsets.UTF_8)
                .build();

        StreamingResponseBody body = out -> dataTransferService.exportTable(
                connectionId, database, schema, tableName, fmt, maxRows, maskSensitiveData, out
        );

        return ResponseEntity.ok()
                .contentType(mediaType)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(body);
    }

    public static String sanitizeExportFilename(String raw) {
        if (raw == null || raw.isBlank()) return "export";
        String cleaned = raw.replaceAll("[^a-zA-Z0-9._-]", "_");
        while (cleaned.startsWith(".")) {
            cleaned = cleaned.substring(1);
        }
        return cleaned.isEmpty() ? "export" : cleaned.substring(0, Math.min(120, cleaned.length()));
    }

    @PostMapping("/{connectionId}/import")
    public ApiResponse<DataImportResult> importTable(
            @PathVariable String connectionId,
            @RequestParam String tableName,
            @RequestParam(required = false) String database,
            @RequestParam(required = false) String schema,
            @RequestParam(defaultValue = "csv") String format,
            @RequestParam("file") MultipartFile file
    ) throws IOException {
        DataImportResult result = dataTransferService.importData(
                connectionId, database, schema, tableName, format, file.getInputStream()
        );
        return ApiResponse.ok(result, "Imported " + result.insertedRows() + " rows into " + tableName);
    }
}
