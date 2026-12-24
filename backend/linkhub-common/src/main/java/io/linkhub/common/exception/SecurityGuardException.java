package io.linkhub.common.exception;

import io.linkhub.common.model.SqlSafetyReport;

public class SecurityGuardException extends LinkHubException {
    private final SqlSafetyReport safetyReport;

    public SecurityGuardException(String code, String message, SqlSafetyReport safetyReport) {
        super(code, message);
        this.safetyReport = safetyReport;
    }

    public SqlSafetyReport getSafetyReport() {
        return safetyReport;
    }
}
