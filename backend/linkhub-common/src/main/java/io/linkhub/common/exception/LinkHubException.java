package io.linkhub.common.exception;

public class LinkHubException extends RuntimeException {
    private final String code;

    public LinkHubException(String code, String message) {
        super(message);
        this.code = code;
    }

    public LinkHubException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
