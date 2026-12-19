package local.inf513.db;

import java.sql.Connection;
import java.sql.SQLException;

/** Opens JDBC database connections for command and email infrastructure. */
@FunctionalInterface
public interface ConnectionFactory {
    Connection open() throws SQLException;
}
