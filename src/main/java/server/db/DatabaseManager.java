package server.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Central entry point for PostgreSQL access on the authoritative GameServer.
 * Manages a HikariCP connection pool and runs Flyway schema migrations on startup.
 */
public class DatabaseManager implements AutoCloseable {
    private final HikariDataSource dataSource;

    public DatabaseManager(DatabaseConfig config) {
        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("cardgame-db-pool");
        hikari.setJdbcUrl(config.url());
        hikari.setUsername(config.user());
        hikari.setPassword(config.password());
        hikari.setMaximumPoolSize(config.maxPoolSize());
        hikari.setMinimumIdle(1);

        hikari.setConnectionTimeout(15_000L);
        hikari.setIdleTimeout(300_000L);
        hikari.setMaxLifetime(600_000L);
        hikari.setKeepaliveTime(60_000L);

        this.dataSource = new HikariDataSource(hikari);
    }

    /**
     * Creates a DatabaseManager from environment variables / ".env" and applies any pending SQL migrations.
     */
    public static DatabaseManager initializeAndMigrate() {
        DatabaseManager manager = new DatabaseManager(DatabaseConfig.load());
        manager.migrate();
        return manager;
    }

    /**
     * Runs versioned SQL migrations from src/main/resources/db/migration.
     * Uses baselineOnMigrate(true) at version 1 so an existing DB initialized manually
     * from db/cardgame_db.sql can safely transition to Flyway without losing data.
     */
    public MigrateResult migrate() {
        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .load();
        return flyway.migrate();
    }

    /**
     * Borrows a pooled JDBC connection. Always use inside try-with-resources.
     */
    public Connection getConnection() throws SQLException {
        return dataSource.getConnection();
    }

    public DataSource getDataSource() {
        return dataSource;
    }

    /**
     * Quick health check verifying connectivity and seeded system bot accounts.
     */
    public List<String> listSeededBots() throws SQLException {
        List<String> bots = new ArrayList<>();
        String sql = "SELECT username FROM player WHERE is_bot = TRUE ORDER BY username";
        try (Connection conn = getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
                bots.add(rs.getString("username"));
            }
        }
        return bots;
    }

    @Override
    public void close() {
        if (!dataSource.isClosed()) {
            dataSource.close();
        }
    }

    /**
     * Standalone smoke test: run this class in IntelliJ to verify your .env connection
     * and apply any pending Flyway migrations to the shared PostgreSQL database.
     */
    public static void main(String[] args) {
        try (DatabaseManager db = DatabaseManager.initializeAndMigrate()) {
            List<String> bots = db.listSeededBots();
            System.out.println("Connected to PostgreSQL and verified Flyway migrations.");
            System.out.println("Seeded bot accounts in DB: " + bots);
        } catch (Exception e) {
            System.err.println("Database check failed: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }
}
