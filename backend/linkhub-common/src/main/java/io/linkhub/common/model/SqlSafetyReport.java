package io.linkhub.common.model;

import io.linkhub.common.enums.SqlRiskLevel;
import java.util.List;

public record SqlSafetyReport(
        SqlRiskLevel riskLevel,
        String statementType,
        boolean writeOperation,
        boolean requiresConfirmation,
        boolean blockedByReadOnly,
        List<String> warnings,
        List<String> affectedTables
) {}
