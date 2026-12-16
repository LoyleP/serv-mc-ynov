package fr.ynov.campus;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Small JDBC connection pool. Without it every query opened a new connection: at 200 players, joins and clicks would
 * hammer MariaDB and could exhaust its max_connections. At most {@code max} connections exist; a caller waits up to
 * {@code waitMs} for a free one and then gets an error instead of piling up threads. Dead connections (MariaDB closes
 * idle ones after wait_timeout) are checked and replaced. Closing a borrowed connection gives it back.
 */
final class ConnectionPool implements AutoCloseable {

    @FunctionalInterface
    interface Factory {
        Connection open() throws SQLException;
    }

    private final Factory factory;
    private final Semaphore permits;
    private final long waitMs;
    private final Deque<Connection> idle = new ArrayDeque<>();
    private volatile boolean closed;

    ConnectionPool(Factory factory, int max, long waitMs) {
        this.factory = factory;
        this.permits = new Semaphore(Math.max(1, max), true);
        this.waitMs = waitMs;
    }

    Connection get() throws SQLException {
        if (closed) throw new SQLException("Connection pool closed");
        try {
            if (!permits.tryAcquire(waitMs, TimeUnit.MILLISECONDS)) {
                throw new SQLException("Database busy: no free connection after " + waitMs + " ms");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLException("Interrupted while waiting for a connection", e);
        }
        try {
            Connection real = null;
            while (real == null) {
                Connection candidate;
                synchronized (idle) {
                    candidate = idle.pollFirst();
                }
                if (candidate == null) {
                    real = factory.open();
                } else if (isAlive(candidate)) {
                    real = candidate;
                } else {
                    quietClose(candidate);
                }
            }
            return wrap(real);
        } catch (SQLException | RuntimeException e) {
            permits.release();
            throw e;
        }
    }

    private static boolean isAlive(Connection c) {
        try {
            return !c.isClosed() && c.isValid(2);
        } catch (SQLException e) {
            return false;
        }
    }

    private Connection wrap(Connection real) {
        AtomicBoolean returned = new AtomicBoolean();
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getName().equals("close") && method.getParameterCount() == 0) {
                if (returned.compareAndSet(false, true)) giveBack(real);
                return null;
            }
            if (method.getName().equals("isClosed") && method.getParameterCount() == 0 && returned.get()) {
                return true;
            }
            if (returned.get()) throw new SQLException("Connection already returned to the pool");
            try {
                return method.invoke(real, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        };
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, handler);
    }

    private void giveBack(Connection real) {
        try {
            boolean reusable = !closed && !real.isClosed();
            if (reusable && !real.getAutoCommit()) {
                real.rollback(); // never leave half a transaction to the next borrower
                real.setAutoCommit(true);
            }
            if (reusable) {
                synchronized (idle) {
                    idle.addFirst(real);
                }
            } else {
                quietClose(real);
            }
        } catch (SQLException e) {
            quietClose(real);
        } finally {
            permits.release();
        }
    }

    private static void quietClose(Connection c) {
        try {
            c.close();
        } catch (SQLException ignored) {
            // already broken
        }
    }

    @Override
    public void close() {
        closed = true;
        synchronized (idle) {
            idle.forEach(ConnectionPool::quietClose);
            idle.clear();
        }
    }
}
