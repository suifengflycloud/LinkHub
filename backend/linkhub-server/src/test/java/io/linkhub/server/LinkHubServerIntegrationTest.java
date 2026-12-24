package io.linkhub.server;

import static org.junit.jupiter.api.Assertions.*;

import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.exception.SecurityGuardException;
import io.linkhub.common.model.ConnectionProfile;
import io.linkhub.common.model.QueryExecuteRequest;
import io.linkhub.common.model.QueryResult;
import io.linkhub.core.DriverRegistry;
import io.linkhub.core.LinkHubWorkspaceService;
import io.linkhub.storage.AuditLogRepository;
import io.linkhub.storage.GlobalSearchRepository;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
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

    @Autowired
    LinkHubWorkspaceService workspaceService;

    @Autowired
    DriverRegistry driverRegistry;

    @Autowired
    AuditLogRepository auditLogRepository;

    @Autowired
    GlobalSearchRepository searchRepository;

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
}
