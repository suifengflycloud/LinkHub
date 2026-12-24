package io.linkhub.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/**
 * Configures the local embedded SQLite metadata & vault database with WAL mode,
 * foreign keys, strict busy timeout, and Flyway schema migrations.
 */
@Configuration
public class SqliteStorageConfig {

    private static final Logger log = LoggerFactory.getLogger(SqliteStorageConfig.class);

    @Bean
    public Path linkhubDataDir(@Value("${linkhub.storage.data-dir:}") String configuredDir) throws IOException {
        Path dir = (configuredDir == null || configuredDir.isBlank())
                ? Path.of(System.getProperty("user.home"), ".linkhub")
                : Path.of(configuredDir);
        Files.createDirectories(dir);
        Files.createDirectories(dir.resolve("samples"));
        return dir;
    }

    @Bean
    public DataSource linkhubDataSource(Path linkhubDataDir) {
        Path dbFile = linkhubDataDir.resolve("linkhub.db");
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);
        config.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
        config.setBusyTimeout(5000);
        config.setTempStore(SQLiteConfig.TempStore.MEMORY);

        SQLiteDataSource dataSource = new SQLiteDataSource(config);
        dataSource.setUrl("jdbc:sqlite:" + dbFile.toAbsolutePath());

        try (Connection conn = dataSource.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode=WAL;");
            stmt.execute("PRAGMA foreign_keys=ON;");
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize LinkHub SQLite database at " + dbFile, e);
        }

        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .load()
                .migrate();

        log.info("LinkHub SQLite storage initialized (WAL + FTS5) at {}", dbFile.toAbsolutePath());
        return dataSource;
    }

    @Bean
    public JdbcTemplate linkhubJdbcTemplate(DataSource linkhubDataSource) {
        return new JdbcTemplate(linkhubDataSource);
    }

    @Bean
    public PlatformTransactionManager linkhubTransactionManager(DataSource linkhubDataSource) {
        return new DataSourceTransactionManager(linkhubDataSource);
    }

    @Bean
    public TransactionTemplate linkhubTransactionTemplate(PlatformTransactionManager linkhubTransactionManager) {
        return new TransactionTemplate(linkhubTransactionManager);
    }
}
