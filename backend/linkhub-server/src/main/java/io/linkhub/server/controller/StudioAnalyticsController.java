package io.linkhub.server.controller;

import io.linkhub.common.model.ApiResponse;
import io.linkhub.common.model.ErDiagramModel;
import io.linkhub.common.model.ExplainPlanTree;
import io.linkhub.common.model.QueryExecuteRequest;
import io.linkhub.common.model.SchemaDiffReport;
import io.linkhub.common.model.VectorProjectionResult;
import io.linkhub.common.model.VectorSearchHit;
import io.linkhub.core.ErDiagramService;
import io.linkhub.core.ExplainAnalyzerService;
import io.linkhub.core.SchemaDiffService;
import io.linkhub.core.VectorProjectionService;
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
@RequestMapping("/api/v1")
public class StudioAnalyticsController {

    private final ErDiagramService erDiagramService;
    private final SchemaDiffService schemaDiffService;
    private final ExplainAnalyzerService explainAnalyzerService;
    private final VectorProjectionService vectorProjectionService;

    public StudioAnalyticsController(
            ErDiagramService erDiagramService,
            SchemaDiffService schemaDiffService,
            ExplainAnalyzerService explainAnalyzerService,
            VectorProjectionService vectorProjectionService
    ) {
        this.erDiagramService = erDiagramService;
        this.schemaDiffService = schemaDiffService;
        this.explainAnalyzerService = explainAnalyzerService;
        this.vectorProjectionService = vectorProjectionService;
    }

    @GetMapping("/rdbms/{connectionId}/er-diagram")
    public ApiResponse<ErDiagramModel> buildErDiagram(
            @PathVariable String connectionId,
            @RequestParam(required = false) String database,
            @RequestParam(required = false) String schema
    ) {
        return ApiResponse.ok(erDiagramService.buildErDiagram(connectionId, database, schema));
    }

    @PostMapping("/rdbms/diff")
    public ApiResponse<SchemaDiffReport> compareSchemas(@RequestBody Map<String, String> body) {
        return ApiResponse.ok(schemaDiffService.compare(
                body.get("sourceConnectionId"),
                body.get("sourceDatabase"),
                body.get("sourceSchema"),
                body.get("targetConnectionId"),
                body.get("targetDatabase"),
                body.get("targetSchema")
        ));
    }

    @PostMapping("/rdbms/explain-tree")
    public ApiResponse<ExplainPlanTree> explainTree(@Valid @RequestBody QueryExecuteRequest req) {
        return ApiResponse.ok(explainAnalyzerService.analyzeExplain(req));
    }

    public record VectorProjectRequest(List<Double> queryVector, List<VectorSearchHit> hits) {}

    @PostMapping("/vector/project")
    public ApiResponse<VectorProjectionResult> projectVectors(@RequestBody VectorProjectRequest req) {
        return ApiResponse.ok(vectorProjectionService.projectTo2D(req.queryVector(), req.hits()));
    }
}
