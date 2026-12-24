package DataPermanence;

import server.db.DatabaseManager;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Provides pooled PostgreSQL connections backed by DatabaseManager
 * (reads environment variables or ".env", uses HikariCP, and runs Flyway migrations).
 */
public class ConnectionFactory {

    private static final Logger LOGGER = Logger.getLogger(ConnectionFactory.class.getName());
    private static volatile DatabaseManager databaseManager;

    private ConnectionFactory() {}

    public static synchronized void useShared(DatabaseManager manager) {
        databaseManager = manager;
    }

    public static DatabaseManager getDatabaseManager() {
        if (databaseManager == null) {
            synchronized (ConnectionFactory.class) {
                if (databaseManager == null) {
                    DatabaseManager created = DatabaseManager.initializeAndMigrate();
                    databaseManager = created;
                    Runtime.getRuntime().addShutdownHook(new Thread(created::close));
                }
            }
        }
        return databaseManager;
    }

    public static Connection getConnection() {
        try {
            return getDatabaseManager().getConnection();
        } catch (SQLException e) {
            LOGGER.log(Level.SEVERE, "Failed to obtain PostgreSQL connection", e);
            return null;
        }
    }

    public static void close(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException e) {
            LOGGER.log(Level.WARNING, "Couldn't close connection", e);
        }
    }

    public static void close(Statement statement) {
        if (statement == null) {
            return;
        }
        try {
            statement.close();
        } catch (SQLException e) {
            LOGGER.log(Level.WARNING, "Couldn't close statement", e);
        }
    }

    public static void close(ResultSet resultSet) {
        if (resultSet == null) {
            return;
        }
        try {
            resultSet.close();
        } catch (SQLException e) {
            LOGGER.log(Level.WARNING, "Couldn't close result set", e);
        }
    }
}
