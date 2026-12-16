package fr.ynov.campus;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Tests for ConnectionPool with fake JDBC connections. Run with ./test.sh. */
public final class ConnectionPoolTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    /** Fake connection: counts opens, can be marked dead, records rollback. */
    static final class Fake {
        final AtomicBoolean alive = new AtomicBoolean(true);
        final AtomicBoolean closed = new AtomicBoolean();
        final AtomicBoolean autoCommit = new AtomicBoolean(true);
        final AtomicBoolean rolledBack = new AtomicBoolean();
        final Connection conn = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (p, m, a) -> switch (m.getName()) {
                    case "isValid" -> alive.get();
                    case "isClosed" -> closed.get();
                    case "close" -> { closed.set(true); yield null; }
                    case "getAutoCommit" -> autoCommit.get();
                    case "setAutoCommit" -> { autoCommit.set((Boolean) a[0]); yield null; }
                    case "rollback" -> { rolledBack.set(true); yield null; }
                    case "hashCode" -> System.identityHashCode(p);
                    case "equals" -> p == a[0];
                    default -> null;
                });
    }

    public static void main(String[] args) throws Exception {
        List<Fake> opened = new ArrayList<>();
        ConnectionPool pool = new ConnectionPool(() -> {
            Fake f = new Fake();
            synchronized (opened) {
                opened.add(f);
            }
            return f.conn;
        }, 3, 300);

        try (Connection c = pool.get()) {
            check("borrowed connection usable", !c.isClosed());
        }
        try (Connection c = pool.get()) {
            check("connection reused instead of reopened", opened.size() == 1);
        }

        Connection a = pool.get();
        Connection b = pool.get();
        Connection c = pool.get();
        long start = System.nanoTime();
        boolean busy = false;
        try {
            pool.get();
        } catch (SQLException e) {
            busy = e.getMessage().contains("busy");
        }
        long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        check("never more than max connections; caller gets an error after the wait", busy && waited >= 250);
        check("max connections opened", opened.size() == 3);
        a.close();
        a.close();
        check("double close returns only once", pool.get() != null);
        boolean stillFull = false;
        try {
            pool.get();
        } catch (SQLException e) {
            stillFull = true;
        }
        check("double close did not create a phantom slot", stillFull);
        check("returned connection refuses use", throwsOnUse(a));
        b.close();
        c.close();

        // Dead idle connection (MariaDB wait_timeout) is replaced.
        Fake last;
        synchronized (opened) {
            opened.forEach(f -> f.alive.set(false));
            last = opened.get(opened.size() - 1);
        }
        int before = opened.size();
        try (Connection fresh = pool.get()) {
            check("dead connection replaced by a new one", opened.size() == before + 1 && last.closed.get());
        }

        // Transaction left open is rolled back before reuse.
        Fake txFake;
        try (Connection tx = pool.get()) {
            tx.setAutoCommit(false);
        }
        synchronized (opened) {
            txFake = opened.stream().filter(f -> f.rolledBack.get()).findFirst().orElse(null);
        }
        check("unfinished transaction rolled back on return", txFake != null && txFake.autoCommit.get());

        // 200 concurrent players: all served, never more than max at once.
        ConnectionPool busyPool = new ConnectionPool(() -> new Fake().conn, 5, 5000);
        AtomicInteger inUse = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger served = new AtomicInteger();
        ExecutorService exec = Executors.newFixedThreadPool(50);
        CountDownLatch done = new CountDownLatch(200);
        for (int i = 0; i < 200; i++) {
            exec.execute(() -> {
                try (Connection x = busyPool.get()) {
                    peak.accumulateAndGet(inUse.incrementAndGet(), Math::max);
                    Thread.sleep(5);
                    inUse.decrementAndGet();
                    served.incrementAndGet();
                } catch (Exception ignored) {
                    // counted as not served
                } finally {
                    done.countDown();
                }
            });
        }
        done.await(30, TimeUnit.SECONDS);
        exec.shutdown();
        check("200 concurrent requests all served", served.get() == 200);
        check("never more than 5 connections in use", peak.get() <= 5);

        pool.close();
        boolean refused = false;
        try {
            pool.get();
        } catch (SQLException e) {
            refused = true;
        }
        check("closed pool refuses new borrows", refused);

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }

    private static boolean throwsOnUse(Connection c) {
        try {
            c.createStatement();
            return false;
        } catch (SQLException e) {
            return true;
        }
    }
}
