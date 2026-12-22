package DataPermanence;
import java.sql.*;
import java.util.logging.Logger;

/**
 * The class in charge of setting up the database connection
 */
public class ConnectionFactory
{
    /**
     * The logger for the connection
     */
    private static final Logger LOGGER = Logger.getLogger(ConnectionFactory.class.getName());
    /**
     * The driver for postgresql
     */
    private static final String DRIVER = "org.postgresql.Driver";
    /**
     * The url of the database
     */
    private static final String DB_URL = System.getenv("DB_URL");
    /**
     * The name of the user
     */
    private static final String USER = System.getenv("DB_USER");
    /**
     * The very original password
     */
    private static final String PASS = System.getenv("DB_PASSWORD");

    /**
     * The singleton instance of the class
     */
    private static ConnectionFactory singleInstance = new ConnectionFactory();

    /**
     * The default constructor
     */
    private ConnectionFactory()
    {
        try {
            Class.forName(DRIVER);
        } catch (ClassNotFoundException e) {
            System.out.println("Driver not found");
        }
    }

    /**
     * The method which establishes a connection
     * @return the connection
     */
    private Connection createConnection()
    {
        Connection connection;

        try {
            connection = DriverManager.getConnection(DB_URL, USER, PASS);
        } catch (SQLException e) {
            System.out.println("Database not found");
            connection = null;
        }

        return connection;
    }

    /**
     * The method which returns the connection
     * @return the connection
     */
    public static Connection getConnection()
    {
        return singleInstance.createConnection();
    }

    /**
     * The method which closes the connection
     * @param connection the connection
     */
    public static void close(Connection connection)
    {
        try {
            connection.close();
        } catch (SQLException e) {
            System.out.println("Couldn't close connection");
        }
    }

    /**
     * The method which closes a statement
     * @param statement a statement
     */
    public static void close(Statement statement)
    {
        try {
            statement.close();
        } catch (SQLException e) {
            System.out.println("Couldn't close statement");
        }
    }

    /**
     * The method which closes a result set
     * @param resultSet the result set
     */
    public static void close(ResultSet resultSet)
    {
        try {
            resultSet.close();
        } catch (SQLException e) {
            System.out.println("Couldn't close result set");
        }
    }
}
