package io.linkhub.server;

import io.linkhub.common.exception.LinkHubException;
import io.linkhub.common.exception.SecurityGuardException;
import io.linkhub.common.model.ApiResponse;
import io.linkhub.common.model.SqlSafetyReport;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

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

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleGeneric(Exception ex) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error("INTERNAL_ERROR", ex.getMessage() != null ? ex.getMessage() : "Unexpected server error"));
    }
}
