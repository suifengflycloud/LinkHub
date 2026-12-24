package io.linkhub.server;

import static org.junit.jupiter.api.Assertions.*;

import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.SecurityGuardException;
import io.linkhub.common.model.ConnectionProfile;
import io.linkhub.common.model.QueryExecuteRequest;
import io.linkhub.common.model.QueryResult;
import io.linkhub.common.model.VectorSearchHit;
import io.linkhub.core.DataTransferService;
import io.linkhub.core.DriverRegistry;
import io.linkhub.core.ErDiagramService;
import io.linkhub.core.ExplainAnalyzerService;
import io.linkhub.core.LinkHubWorkspaceService;
import io.linkhub.core.SchemaDiffService;
import io.linkhub.core.VectorProjectionService;
import io.linkhub.storage.AuditLogRepository;
import io.linkhub.storage.GlobalSearchRepository;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest
class LinkHubServerIntegrationTest {

    @TempDir
    static Path tempDir;

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry registry) {
        registry.add("linkhub.storage.data-dir", () -> tempDir.toAbsolutePath().toString());
        registry.add("linkhub.security.dev-mode", () -> "true");
    }

    @Autowired LinkHubWorkspaceService workspaceService;
    @Autowired DriverRegistry driverRegistry;
    @Autowired AuditLogRepository auditLogRepository;
    @Autowired GlobalSearchRepository searchRepository;
    @Autowired ErDiagramService erDiagramService;
    @Autowired SchemaDiffService schemaDiffService;
    @Autowired ExplainAnalyzerService explainAnalyzerService;
    @Autowired VectorProjectionService vectorProjectionService;
    @Autowired DataTransferService dataTransferService;

    @Test
    void allNineteenDataSourceDriversAreRegistered() {
        for (DataSourceType type : DataSourceType.values()) {
            assertNotNull(driverRegistry.getDriver(type), "Missing driver implementation for " + type);
        }
        assertEquals(19, driverRegistry.registeredTypes().size());
    }

    @Test
    void fullStackSandboxQueryMaskingGuardrailsAndAuditChain() {
        List<ConnectionProfile> connections = workspaceService.listConnections();
        assertFalse(connections.isEmpty(), "Sample SQLite connections should be seeded");

        ConnectionProfile devDemo = connections.stream()
                .filter(c -> !c.readOnly())
                .findFirst()
                .orElseThrow();

        // 1. Test connection & table metadata
        var testRes = workspaceService.testSavedConnection(devDemo.id());
        assertTrue(testRes.connected());

        var tables = workspaceService.listTables(devDemo.id(), "main", null);
        assertTrue(tables.size() >= 4);

        var usersSchema = workspaceService.getTableDetails(devDemo.id(), "main", null, "users");
        assertFalse(usersSchema.columns().isEmpty());

        // 2. Execute query with PII masking enabled
        QueryResult masked = workspaceService.executeSql(new QueryExecuteRequest(
                devDemo.id(), "main", null,
                "SELECT id, full_name, email, phone_number, api_token_hash FROM users LIMIT 5",
                100, 0, true, false, null
        ));
        assertEquals(5, masked.rows().size());
        assertTrue(masked.masked());
        assertEquals("••••••••••••", masked.rows().getFirst().get(4));

        // 3. Verify AST guardrail blocks unconfirmed DELETE without WHERE
        assertThrows(SecurityGuardException.class, () -> workspaceService.executeSql(new QueryExecuteRequest(
                devDemo.id(), "main", null,
                "DELETE FROM orders",
                100, 0, false, false, null
        )));

        // 4. Verify FTS5 global search works
        var hits = searchRepository.search("Revenue", 10);
        assertFalse(hits.isEmpty());

        // 5. Verify hash-chained audit trail integrity
        assertTrue(auditLogRepository.verifyChainIntegrity());
    }

    @Test
    void phase3ErDiagramSchemaDiffExplainPcaAndTransfer() throws Exception {
        List<ConnectionProfile> connections = workspaceService.listConnections();
        ConnectionProfile devDemo = connections.stream().filter(c -> !c.readOnly()).findFirst().orElseThrow();
        ConnectionProfile prodDemo = connections.stream().filter(ConnectionProfile::readOnly).findFirst().orElseThrow();

        // 1. ER Diagram with foreign key edges
        var er = erDiagramService.buildErDiagram(devDemo.id(), "main", null);
        assertEquals(4, er.tables().size());
        assertTrue(er.relationships().size() >= 3, "Should detect orders->users and order_items->orders/products FKs");

        // 2. Cross-connection Schema Diff
        var diff = schemaDiffService.compare(devDemo.id(), "main", null, prodDemo.id(), "main", null);
        assertEquals(4, diff.summary().identicalTables());
        assertEquals(0, diff.summary().modifiedTables());

        // 3. Visual EXPLAIN Tree Analyzer
        var plan = explainAnalyzerService.analyzeExplain(new QueryExecuteRequest(
                devDemo.id(), "main", null,
                "SELECT o.order_no, u.full_name FROM orders o JOIN users u ON u.id = o.user_id WHERE o.status = 'PAID'",
                100, 0, false, false, null
        ));
        assertFalse(plan.roots().isEmpty());
        assertFalse(plan.recommendations().isEmpty());

        // 4. Vector 2D PCA Projection
        var pca = vectorProjectionService.projectTo2D(
                List.of(1.0, 0.2, 0.5, -0.3, 0.8, 0.1),
                List.of(
                        new VectorSearchHit("doc-1", 0.96, Map.of("title", "Vector DB"), List.of(0.95, 0.25, 0.45, -0.25, 0.78, 0.12)),
                        new VectorSearchHit("doc-2", 0.72, Map.of("title", "SQL Engine"), List.of(0.3, -0.8, 0.1, 0.6, 0.2, -0.5)),
                        new VectorSearchHit("doc-3", 0.88, Map.of("title", "Hybrid Search"), List.of(0.82, 0.1, 0.62, -0.1, 0.65, 0.2))
                )
        );
        assertEquals("PCA (Dual Gram 2D)", pca.method());
        assertEquals(4, pca.points().size());
        assertTrue(pca.varianceExplainedPct() > 50.0);

        // 5. Streaming SQL Export & Transactional CSV Batch Import
        ByteArrayOutputStream exportOut = new ByteArrayOutputStream();
        dataTransferService.exportTable(devDemo.id(), "main", null, "products", "sql", 50, false, exportOut);
        String sqlDump = exportOut.toString(StandardCharsets.UTF_8);
        assertTrue(sqlDump.contains("INSERT INTO \"products\""));

        String csvPayload = """
                sku,name,category,unit_price,stock_qty,rating,updated_at
                SKU-P3-99,LinkHub Quantum Router,Networking,999.50,42,4.99,2026-12-24T10:00:00Z
                """;
        var importRes = dataTransferService.importData(
                devDemo.id(), "main", null, "products", "csv",
                new ByteArrayInputStream(csvPayload.getBytes(StandardCharsets.UTF_8))
        );
        assertEquals(1, importRes.insertedRows());
        assertTrue(auditLogRepository.verifyChainIntegrity());
    }

    @Test
    void securityHardeningAndAuditFixesRegressionTest() throws Exception {
        ConnectionProfile devDemo = workspaceService.listConnections().stream()
                .filter(c -> !c.readOnly())
                .findFirst()
                .orElseThrow();

        // 1. EXPLAIN must block write/chained statements
        assertThrows(SecurityGuardException.class, () -> explainAnalyzerService.analyzeExplain(
                new QueryExecuteRequest(devDemo.id(), "main", null, "SELECT 1; DROP TABLE users", 10, 0, false, false, null)
        ));

        // 2. Content-Disposition filename sanitization prevents CRLF / quote / path traversal injection
        String sanitized = io.linkhub.server.controller.DataTransferController.sanitizeExportFilename(
                "../../users\"\r\nX-Injected: evil"
        );
        assertFalse(sanitized.contains("\r"));
        assertFalse(sanitized.contains("\n"));
        assertFalse(sanitized.contains("\""));
        assertFalse(sanitized.contains("/"));
        assertFalse(sanitized.startsWith("."));

        // 3. Streaming JSON export + UTF-8 BOM & RFC-4180 multi-line quoted CSV import
        ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
        dataTransferService.exportTable(devDemo.id(), "main", null, "products", "json", 20, false, jsonOut);
        String jsonStr = jsonOut.toString(StandardCharsets.UTF_8).trim();
        assertTrue(jsonStr.startsWith("[") && jsonStr.endsWith("]"));

        String bomMultilineCsv = "\uFEFFsku,name,category,unit_price,stock_qty,rating,updated_at\r\n"
                + "SKU-BOM-01,\"Multi-Line\nQuoted \"\"Pro\"\" Hub\",Hardware,199.00,15,4.95,2026-12-24T12:00:00Z\r\n";
        var bomImport = dataTransferService.importData(
                devDemo.id(), "main", null, "products", "csv",
                new ByteArrayInputStream(bomMultilineCsv.getBytes(StandardCharsets.UTF_8))
        );
        assertEquals(1, bomImport.insertedRows());
        assertTrue(auditLogRepository.verifyChainIntegrity());
    }
}
