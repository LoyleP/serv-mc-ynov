package fr.ynov.campus;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Opens and ends SQLite transactions itself. The driver starts the next transaction inside commit(): when the file is
 * busy at that moment, commit() fails although everything was saved, and a payment that went through looks refused.
 */
final class SqliteTransactions {

    private SqliteTransactions() {
    }

    static Connection wrap(Connection real) {
        boolean[] open = {false}; // a pooled connection is used by one thread at a time
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
            switch (method.getName()) {
                case "getAutoCommit" -> {
                    return !open[0];
                }
                case "setAutoCommit" -> {
                    boolean auto = (Boolean) args[0];
                    if (auto == !open[0]) return null;
                    run(real, auto ? "COMMIT" : "BEGIN IMMEDIATE"); // two transactions at once wait for each other instead of failing
                    open[0] = !auto;
                    return null;
                }
                case "commit" -> {
                    if (open[0]) run(real, "COMMIT");
                    open[0] = false;
                    return null;
                }
                case "rollback" -> {
                    if (open[0]) run(real, "ROLLBACK");
                    open[0] = false;
                    return null;
                }
                default -> {
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                }
            }
        });
    }

    private static void run(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }
}
