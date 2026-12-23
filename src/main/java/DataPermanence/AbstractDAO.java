package DataPermanence;


import java.beans.IntrospectionException;
import java.beans.PropertyDescriptor;
import java.lang.reflect.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The class from which the other DAOs inherit CRUD behavior
 * @param <T> The type which the DAO is meant to perform CRUD operations for
 */
public class AbstractDAO<T>
{
    /**
     * The logger for the class
     */
    protected static final Logger LOGGER = Logger.getLogger(AbstractDAO.class.getName());

    /**
     * The type of the class on which we perform CRUD operations; its name coincides with the database name
     */
    private final Class<T> type;

    /**
     * The constructor for the class which also defines the type for which we perform CRUDs
     */
    @SuppressWarnings("unchecked")
    public AbstractDAO() {
        this.type = (Class<T>) ((ParameterizedType) getClass().getGenericSuperclass()).getActualTypeArguments()[0];
    }

    protected String getTableName() { return type.getSimpleName(); }

    protected String getIdColumnName() { return "id"; }

    /**
     * The method which creates a select query based on a given field
     * @param field the column after which the select is performed
     * @return the string equivalent to the SQL query
     */
    protected String createSelectQuery(String field) {
        StringBuilder sb = new StringBuilder();
        sb.append("SELECT ");
        sb.append(" * ");
        sb.append(" FROM ");
        sb.append('"');
        sb.append(getTableName());
        sb.append('"');
        sb.append(" WHERE " + field + " =?");
        return sb.toString();
    }

    /**
     * The method which creates a select all query
     * @return the string equivalent to the SQL query
     */
    private String createSelectQuery() {
        StringBuilder sb = new StringBuilder();
        sb.append("SELECT ");
        sb.append(" * ");
        sb.append(" FROM ");
        sb.append('"');
        sb.append(getTableName());
        sb.append('"');
        return sb.toString();
    }

    /**
     * The method which creates an insert query
     * @return the string equivalent to the SQL query
     */
    protected String createInsertQuery(T item) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("INSERT INTO ");
            sb.append('"');
            sb.append(getTableName());
            sb.append('"');
            sb.append(" (");

            int count = 0;
            for (Field field : type.getDeclaredFields())
                count++;

            count--;

            int countCpy = count;

            for (Field field : type.getDeclaredFields())
                if (!field.getName().equals(getIdColumnName())) {
                    sb.append(field.getName());
                    countCpy--;
                    if (countCpy > 0) sb.append(", ");
                }

            sb.append(") values (");

            for (Field field : type.getDeclaredFields())
                if (!field.getName().equals(getIdColumnName())) {
                    String fieldName = field.getName();
                    PropertyDescriptor propertyDescriptor = new PropertyDescriptor(fieldName, type);
                    Method method = propertyDescriptor.getReadMethod();
                    Object value = method.invoke(item);

                    if (value instanceof String)
                        sb.append("'");
                    sb.append(value);
                    if (value instanceof String)
                        sb.append("'");
                    count--;
                    if (count > 0) sb.append(", ");
                }

            sb.append(")");

            return sb.toString();
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    /**
     * The method which creates an update query
     * @return the string equivalent to the SQL query
     */
    private String createUpdateQuery(T item) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("UPDATE ");
            sb.append('"');
            sb.append(getTableName());
            sb.append('"');
            sb.append(" SET ");

            int count = 0;
            for (Field field : type.getDeclaredFields())
                count++;

            count--;

            for (Field field : type.getDeclaredFields())
                if (!field.getName().equals(getIdColumnName())) {
                    String fieldName = field.getName();
                    PropertyDescriptor propertyDescriptor = new PropertyDescriptor(fieldName, type);
                    Method method = propertyDescriptor.getReadMethod();
                    Object value = method.invoke(item);

                    sb.append(fieldName);
                    sb.append(" = ");

                    if (value instanceof String)
                        sb.append("'");
                    sb.append(value);
                    if (value instanceof String)
                        sb.append("'");
                    count--;
                    if (count > 0) sb.append(", ");
                }

            sb.append(" WHERE ");

            for (Field field : type.getDeclaredFields())
                if (field.getName().equals(getIdColumnName())) {
                    String fieldName = field.getName();
                    PropertyDescriptor propertyDescriptor = new PropertyDescriptor(fieldName, type);
                    Method method = propertyDescriptor.getReadMethod();
                    Object value = method.invoke(item);

                    sb.append(fieldName);
                    sb.append(" = ");

                    if (value instanceof String)
                        sb.append("'");
                    sb.append(value);
                    if (value instanceof String)
                        sb.append("'");
                }

            return sb.toString();
        } catch (Exception e) {
            e.printStackTrace();
        }

        return null;
    }

    /**
     * The method which creates a delete query based on a field
     * @param field the column after which the delete is performed
     * @return the string equivalent to the SQL query
     */
    private String createDeleteQuery(String field) {
        StringBuilder sb = new StringBuilder();
        sb.append("DELETE FROM ");
        sb.append('"');
        sb.append(getTableName());
        sb.append('"');
        sb.append(" WHERE " + field + " =?");
        return sb.toString();
    }

    /**
     * The method which finds all the elements inside the respective table
     * @return the list of elements
     */
    public List<T> findAll() {
        Connection connection = null;
        PreparedStatement statement = null;
        ResultSet resultSet = null;
        String query = createSelectQuery();

        try {
            connection = ConnectionFactory.getConnection();
            statement = connection.prepareStatement(query);
            resultSet = statement.executeQuery();

            return createObjects(resultSet);
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            ConnectionFactory.close(resultSet);
            ConnectionFactory.close(statement);
            ConnectionFactory.close(connection);
        }

        return null;
    }

    /**
     * The method which searches for a specific element inside the database
     * @param id the id for the needed element
     * @return the required element
     */
    public T findById(int id) {
        Connection connection = null;
        PreparedStatement statement = null;
        ResultSet resultSet = null;
        String query = createSelectQuery(getIdColumnName());
        try {
            connection = ConnectionFactory.getConnection();
            statement = connection.prepareStatement(query);
            statement.setInt(1, id);
            resultSet = statement.executeQuery();

            List<T> results = createObjects(resultSet);
            return results.isEmpty() ? null : results.get(0);
        } catch (SQLException e) {
            LOGGER.log(Level.WARNING, type.getName() + "DAO:findById " + e.getMessage());
        } finally {
            ConnectionFactory.close(resultSet);
            ConnectionFactory.close(statement);
            ConnectionFactory.close(connection);
        }
        return null;
    }

    /**
     * The method which creates the template element based on a SQL result set
     * @param resultSet the SQL result set containing the needed data
     * @return the list of all elements inside the SQL result set in the required format
     */
    protected List<T> createObjects(ResultSet resultSet) {
        List<T> list = new ArrayList<T>();

        try {
            Constructor<T> ctor = type.getDeclaredConstructor();
            ctor.setAccessible(true);

            while (resultSet.next()) {
                T instance = (T)ctor.newInstance();
                for (Field field : type.getDeclaredFields()) {
                    String fieldName = field.getName();
                    Object value = resultSet.getObject(fieldName);
                    PropertyDescriptor propertyDescriptor = new PropertyDescriptor(fieldName, type);
                    Method method = propertyDescriptor.getWriteMethod();
                    method.invoke(instance, value);
                }
                list.add(instance);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return list;
    }

    /**
     * The method which inserts a given element
     * @param t the element of the template type which needs to be inserted
     * @return the value 0 if the insert was successful and -1 if an error was encountered
     */
    public int insert(T t) {
        Connection connection = null;
        PreparedStatement statement = null;
        String query = createInsertQuery(t);

        try {
            connection = ConnectionFactory.getConnection();
            statement = connection.prepareStatement(query);
            statement.executeUpdate();

            return 0;
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            ConnectionFactory.close(statement);
            ConnectionFactory.close(connection);
        }

        return -1;
    }

    /**
     * The method which updates a given element
     * @param t the element of the template type which needs to be updated
     * @return the value 0 if the insert was successful and -1 if an error was encountered
     */
    public int update(T t) {
        Connection connection = null;
        PreparedStatement statement = null;
        String query = createUpdateQuery(t);

        try {
            connection = ConnectionFactory.getConnection();
            statement = connection.prepareStatement(query);
            statement.executeUpdate();

            return 0;
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            ConnectionFactory.close(statement);
            ConnectionFactory.close(connection);
        }

        return -1;
    }

    /**
     * The method which deletes a given element using its id
     * @param id the id of the deleted element
     * @return the value 0 if the insert was successful and -1 if an error was encountered
     */
    public int deleteById(int id) {
        Connection connection = null;
        PreparedStatement statement = null;
        String query = createDeleteQuery(getIdColumnName());

        try {
            connection = ConnectionFactory.getConnection();
            statement = connection.prepareStatement(query);
            statement.setInt(1, id);
            statement.executeUpdate();

            return 0;
        } catch (Exception e) {
            e.printStackTrace();
        } finally {
            ConnectionFactory.close(statement);
            ConnectionFactory.close(connection);
        }

        return -1;
    }
}