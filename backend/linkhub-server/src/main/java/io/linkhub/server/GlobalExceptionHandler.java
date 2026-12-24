package io.linkhub.server;

import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.exception.SecurityGuardException;
import io.linkhub.common.model.ApiResponse;
import io.linkhub.common.model.SqlSafetyReport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(SecurityGuardException.class)
    public ResponseEntity<ApiResponse<SqlSafetyReport>> handleSecurityGuard(SecurityGuardException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResponse.error(ex.getCode(), ex.getMessage(), ex.getSafetyReport()));
    }

    @ExceptionHandler(LinkHubException.class)
    public ResponseEntity<ApiResponse<Void>> handleLinkHub(LinkHubException ex) {
        HttpStatus status = switch (ex.getCode()) {
            case "CONNECTION_NOT_FOUND" -> HttpStatus.NOT_FOUND;
            case "VAULT_LOCKED", "VAULT_BAD_PASSPHRASE" -> HttpStatus.LOCKED;
            case "READ_ONLY_BLOCKED" -> HttpStatus.FORBIDDEN;
            default -> HttpStatus.BAD_REQUEST;
        };
        return ResponseEntity.status(status).body(ApiResponse.error(ex.getCode(), ex.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException ex) {
        String msg = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .findFirst()
                .orElse("Invalid request payload");
        return ResponseEntity.badRequest().body(ApiResponse.error("VALIDATION_ERROR", msg));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleUploadTooLarge(MaxUploadSizeExceededException ex) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(ApiResponse.error("FILE_TOO_LARGE", "Uploaded file exceeds maximum allowed size (50MB)."));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGeneric(Exception ex) {
        log.error("Unhandled LinkHub server error", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error("INTERNAL_ERROR", ex.getMessage() != null ? ex.getMessage() : "Unexpected server error"));
    }
}
