package io.linkhub.storage;

import io.linkhub.common.enums.DataSourceType;
import io.linkhub.common.enums.EnvironmentTag;
import io.linkhub.common.enums.SqlRiskLevel;
import io.linkhub.common.model.ConnectionProfile;
import io.linkhub.common.model.ConnectionSaveRequest;
import jakarta.annotation.PostConstruct;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Seeds a realistic local SQLite sandbox database on first run so users can immediately
 * test SQL autocomplete, Canvas million-row grid rendering, PII data masking, EXPLAIN plans,
 * and production SQL safety guardrails out of the box.
 */
@Component
public class SampleWorkspaceSeeder {

    private static final Logger log = LoggerFactory.getLogger(SampleWorkspaceSeeder.class);

    private final Path dataDir;
    private final ConnectionRepository connectionRepository;
    private final SavedScriptRepository scriptRepository;
    private final AuditLogRepository auditLogRepository;

    public SampleWorkspaceSeeder(
            Path linkhubDataDir,
            ConnectionRepository connectionRepository,
            SavedScriptRepository scriptRepository,
            AuditLogRepository auditLogRepository
    ) {
        this.dataDir = linkhubDataDir;
        this.connectionRepository = connectionRepository;
        this.scriptRepository = scriptRepository;
        this.auditLogRepository = auditLogRepository;
    }

    @PostConstruct
    public void seedIfEmpty() {
        try {
            Path sampleDb = dataDir.resolve("samples").resolve("linkhub_commerce_demo.db");
            if (!Files.exists(sampleDb)) {
                createSampleDatabase(sampleDb);
            }
            if (connectionRepository.findAll().isEmpty()) {
                ConnectionProfile demoConn = connectionRepository.save(new ConnectionSaveRequest(
                        null,
                        "Commerce Analytics (Local SQLite)",
                        "Demo Sandbox",
                        DataSourceType.SQLITE,
                        EnvironmentTag.DEV,
                        sampleDb.toAbsolutePath().toString(),
                        0,
                        "main",
                        "",
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        null,
                        "#38BDF8",
                        "Built-in interactive SQLite sandbox with realistic users, products, orders & PII fields.",
                        Map.of("journal_mode", "WAL")
                ));

                connectionRepository.save(new ConnectionSaveRequest(
                        null,
                        "Billing Ledger Replica (Prod Guard Demo)",
                        "Demo Sandbox",
                        DataSourceType.SQLITE,
                        EnvironmentTag.PROD,
                        sampleDb.toAbsolutePath().toString(),
                        0,
                        "main",
                        "",
                        null,
                        null,
                        null,
                        null,
                        false,
                        true,
                        null,
                        "#EF4444",
                        "Marked PROD + Read-Only to demonstrate LinkHub production safety guardrails.",
                        Map.of()
                ));

                scriptRepository.save(
                        null,
                        "Revenue by Category & Region",
                        "Analytics",
                        demoConn.id(),
                        "sql",
                        """
                        SELECT
                            p.category,
                            u.region,
                            COUNT(DISTINCT o.id) AS total_orders,
                            ROUND(SUM(o.total_amount), 2) AS gross_revenue,
                            ROUND(AVG(o.total_amount), 2) AS avg_order_value
                        FROM orders o
                        JOIN users u ON u.id = o.user_id
                        JOIN order_items oi ON oi.order_id = o.id
                        JOIN products p ON p.id = oi.product_id
                        WHERE o.status IN ('PAID', 'SHIPPED', 'DELIVERED')
                        GROUP BY p.category, u.region
                        ORDER BY gross_revenue DESC;
                        """,
                        "Multi-table revenue rollup with aggregation"
                );

                scriptRepository.save(
                        null,
                        "Customer PII Masking Preview",
                        "Security",
                        demoConn.id(),
                        "sql",
                        """
                        -- Toggle the Privacy Masking eye icon in the top bar to see automatic PII redaction
                        SELECT id, full_name, email, phone_number, api_token_hash, tier, region, created_at
                        FROM users
                        ORDER BY id ASC
                        LIMIT 100;
                        """,
                        "Verify automatic masking of email, phone_number, and api_token_hash columns"
                );

                scriptRepository.save(
                        null,
                        "High-Risk Guardrail Test (Blocked)",
                        "Security",
                        demoConn.id(),
                        "sql",
                        """
                        -- Try executing this statement to verify AST-based SQL Safety Guardrails
                        DELETE FROM orders;
                        """,
                        "Demonstrates CRITICAL warning when DELETE lacks a WHERE clause"
                );

                auditLogRepository.append(
                        "WORKSPACE_INIT",
                        demoConn.id(),
                        demoConn.name(),
                        EnvironmentTag.DEV.name(),
                        SqlRiskLevel.SAFE,
                        "Initialized LinkHub encrypted SQLite workspace & demo sandbox",
                        "WAL mode enabled, FTS5 indexes active, AES-256-GCM vault online",
                        true,
                        0
                );
                log.info("Seeded LinkHub demo SQLite sandbox at {}", sampleDb.toAbsolutePath());
            }
        } catch (Exception e) {
            log.warn("Sample workspace seeder skipped due to error: {}", e.getMessage());
        }
    }

    private void createSampleDatabase(Path dbPath) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath())) {
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA foreign_keys = ON;");
                st.execute("""
                        CREATE TABLE users (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            full_name TEXT NOT NULL,
                            email TEXT NOT NULL UNIQUE,
                            phone_number TEXT NOT NULL,
                            api_token_hash TEXT NOT NULL,
                            tier TEXT NOT NULL DEFAULT 'STANDARD',
                            region TEXT NOT NULL,
                            is_active INTEGER NOT NULL DEFAULT 1,
                            created_at TEXT NOT NULL
                        );
                        """);
                st.execute("""
                        CREATE TABLE products (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            sku TEXT NOT NULL UNIQUE,
                            name TEXT NOT NULL,
                            category TEXT NOT NULL,
                            unit_price REAL NOT NULL,
                            stock_qty INTEGER NOT NULL,
                            rating REAL NOT NULL,
                            updated_at TEXT NOT NULL
                        );
                        """);
                st.execute("""
                        CREATE TABLE orders (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            order_no TEXT NOT NULL UNIQUE,
                            user_id INTEGER NOT NULL REFERENCES users(id),
                            status TEXT NOT NULL,
                            payment_method TEXT NOT NULL,
                            total_amount REAL NOT NULL,
                            latency_ms INTEGER NOT NULL,
                            created_at TEXT NOT NULL
                        );
                        """);
                st.execute("""
                        CREATE TABLE order_items (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            order_id INTEGER NOT NULL REFERENCES orders(id),
                            product_id INTEGER NOT NULL REFERENCES products(id),
                            quantity INTEGER NOT NULL,
                            unit_price REAL NOT NULL
                        );
                        """);
                st.execute("CREATE INDEX idx_orders_user_id ON orders(user_id);");
                st.execute("CREATE INDEX idx_orders_status ON orders(status);");
                st.execute("CREATE INDEX idx_order_items_order_id ON order_items(order_id);");
                st.execute("CREATE INDEX idx_products_category ON products(category);");
            }

            String[] regions = {"AP-East", "US-West", "EU-Central", "AP-South", "US-East"};
            String[] tiers = {"ENTERPRISE", "PRO", "STANDARD", "PRO", "STANDARD"};
            String[] firstNames = {"Lin", "Chen", "Zhang", "Alex", "Elena", "Marcus", "Yuki", "Liam", "Sophia", "Wei"};
            String[] lastNames = {"Zhou", "Wang", "Vance", "Mercer", "Tanaka", "Patel", "Keller", "Silva", "Huang", "Brooks"};

            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO users(full_name, email, phone_number, api_token_hash, tier, region, is_active, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                for (int i = 1; i <= 250; i++) {
                    String fn = firstNames[i % firstNames.length];
                    String ln = lastNames[(i * 3) % lastNames.length];
                    String name = fn + " " + ln;
                    String email = (fn + "." + ln + i + "@acme-cloud.io").toLowerCase();
                    String phone = String.format("+86 138%04d%04d", (i * 17) % 10000, (i * 73) % 10000);
                    String token = "lh_live_" + Integer.toHexString(i * 987654321) + "a9f4c2e1";
                    ps.setString(1, name);
                    ps.setString(2, email);
                    ps.setString(3, phone);
                    ps.setString(4, token);
                    ps.setString(5, tiers[i % tiers.length]);
                    ps.setString(6, regions[i % regions.length]);
                    ps.setInt(7, i % 19 == 0 ? 0 : 1);
                    ps.setString(8, String.format("2026-%02d-%02dT%02d:15:00Z", (i % 12) + 1, (i % 27) + 1, i % 24));
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            String[][] products = {
                    {"SKU-NVME-01", "Titanium NVMe SSD 4TB", "Storage", "389.00", "142", "4.9"},
                    {"SKU-GPU-02", "Tensor Compute Node X2", "AI Compute", "2499.00", "28", "4.95"},
                    {"SKU-MON-03", "ProDisplay 6K Studio Matte", "Displays", "1899.00", "54", "4.8"},
                    {"SKU-KEY-04", "Machined Aluminum Mechanical Keyboard", "Peripherals", "269.00", "310", "4.85"},
                    {"SKU-NET-05", "10GbE Managed Core Switch", "Networking", "649.00", "76", "4.7"},
                    {"SKU-SEC-06", "FIDO2 Hardware Security Key Pro", "Security", "79.00", "820", "4.92"},
                    {"SKU-MEM-07", "ECC DDR5 128GB Workstation Kit", "Memory", "529.00", "95", "4.88"},
                    {"SKU-SRV-08", "Edge Inference Mini Cluster", "AI Compute", "3299.00", "19", "4.97"}
            };

            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO products(sku, name, category, unit_price, stock_qty, rating, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, '2026-12-20T08:00:00Z')
                    """)) {
                for (String[] p : products) {
                    ps.setString(1, p[0]);
                    ps.setString(2, p[1]);
                    ps.setString(3, p[2]);
                    ps.setDouble(4, Double.parseDouble(p[3]));
                    ps.setInt(5, Integer.parseInt(p[4]));
                    ps.setDouble(6, Double.parseDouble(p[5]));
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            String[] statuses = {"DELIVERED", "PAID", "SHIPPED", "DELIVERED", "PENDING", "REFUNDED"};
            String[] methods = {"STRIPE_CARD", "WIRE_TRANSFER", "ALIPAY_PRO", "APPLE_PAY"};

            try (PreparedStatement psOrder = conn.prepareStatement("""
                    INSERT INTO orders(order_no, user_id, status, payment_method, total_amount, latency_ms, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """);
                 PreparedStatement psItem = conn.prepareStatement("""
                    INSERT INTO order_items(order_id, product_id, quantity, unit_price)
                    VALUES (?, ?, ?, ?)
                    """)) {
                for (int i = 1; i <= 1200; i++) {
                    int userId = (i % 250) + 1;
                    int productId = (i % products.length) + 1;
                    int qty = (i % 4) + 1;
                    double unitPrice = Double.parseDouble(products[productId - 1][3]);
                    double total = Math.round(unitPrice * qty * 100.0) / 100.0;

                    psOrder.setString(1, String.format("ORD-2026-%06d", i));
                    psOrder.setInt(2, userId);
                    psOrder.setString(3, statuses[i % statuses.length]);
                    psOrder.setString(4, methods[i % methods.length]);
                    psOrder.setDouble(5, total);
                    psOrder.setInt(6, 12 + (i * 19) % 140);
                    psOrder.setString(7, String.format("2026-%02d-%02dT%02d:%02d:00Z", (i % 12) + 1, (i % 27) + 1, i % 24, i % 60));
                    psOrder.addBatch();

                    psItem.setInt(1, i);
                    psItem.setInt(2, productId);
                    psItem.setInt(3, qty);
                    psItem.setDouble(4, unitPrice);
                    psItem.addBatch();
                }
                psOrder.executeBatch();
                psItem.executeBatch();
            }
            conn.commit();
        }
    }
}
