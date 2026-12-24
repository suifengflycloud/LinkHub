package io.linkhub.server.controller;

import io.linkhub.common.model.ApiResponse;
import io.linkhub.common.model.DatabaseObjectSummary;
import io.linkhub.common.model.QueryExecuteRequest;
import io.linkhub.common.model.QueryResult;
import io.linkhub.common.model.SqlSafetyReport;
import io.linkhub.common.model.TableDetails;
import io.linkhub.core.LinkHubWorkspaceService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/rdbms")
public class RdbmsController {

    private final LinkHubWorkspaceService workspaceService;

    public RdbmsController(LinkHubWorkspaceService workspaceService) {
        this.workspaceService = workspaceService;
    }

    @GetMapping("/{connectionId}/databases")
    public ApiResponse<List<String>> listDatabases(@PathVariable String connectionId) {
        return ApiResponse.ok(workspaceService.listDatabases(connectionId));
    }

    @GetMapping("/{connectionId}/tables")
    public ApiResponse<List<DatabaseObjectSummary>> listTables(
            @PathVariable String connectionId,
            @RequestParam(required = false) String database,
            @RequestParam(required = false) String schema
    ) {
        return ApiResponse.ok(workspaceService.listTables(connectionId, database, schema));
    }

    @GetMapping("/{connectionId}/tables/{tableName}")
    public ApiResponse<TableDetails> getTableDetails(
            @PathVariable String connectionId,
            @PathVariable String tableName,
            @RequestParam(required = false) String database,
            @RequestParam(required = false) String schema
    ) {
        return ApiResponse.ok(workspaceService.getTableDetails(connectionId, database, schema, tableName));
    }

    @PostMapping("/safety-check")
    public ApiResponse<SqlSafetyReport> checkSqlSafety(@RequestBody Map<String, String> body) {
        return ApiResponse.ok(workspaceService.inspectSqlSafety(body.get("connectionId"), body.get("sql")));
    }

    @PostMapping("/query")
    public ApiResponse<QueryResult> executeQuery(@Valid @RequestBody QueryExecuteRequest request) {
        return ApiResponse.ok(workspaceService.executeSql(request));
    }

    @PostMapping("/explain")
    public ApiResponse<QueryResult> explainQuery(@Valid @RequestBody QueryExecuteRequest request) {
        return ApiResponse.ok(workspaceService.explainSql(request));
    }

    @PostMapping("/{connectionId}/cancel/{executionId}")
    public ApiResponse<Map<String, Boolean>> cancelQuery(
            @PathVariable String connectionId,
            @PathVariable String executionId
    ) {
        return ApiResponse.ok(Map.of("cancelled", workspaceService.cancelQuery(connectionId, executionId)));
    }

    @PostMapping("/{connectionId}/cell-update")
    @SuppressWarnings("unchecked")
    public ApiResponse<Map<String, Integer>> updateCell(
            @PathVariable String connectionId,
            @RequestBody Map<String, Object> body
    ) {
        int updated = workspaceService.updateCell(
                connectionId,
                (String) body.get("database"),
                (String) body.get("schema"),
                (String) body.get("tableName"),
                (String) body.get("columnName"),
                body.get("newValue"),
                (Map<String, Object>) body.get("primaryKeyValues")
        );
        return ApiResponse.ok(Map.of("updatedRows", updated));
    }
}
