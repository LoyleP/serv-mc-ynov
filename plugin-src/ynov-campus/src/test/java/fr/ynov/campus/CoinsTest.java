package fr.ynov.campus;

/** Tests for Ycoins amounts. Run with ./test.sh. */
public final class CoinsTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        check("format small", CoinStore.format(5).equals("5 YC"));
        check("format thousands", CoinStore.format(1250).equals("1 250 YC"));
        check("format millions", CoinStore.format(1_000_000).equals("1 000 000 YC"));
        check("parse plain", CoinStore.parseAmount("250") == 250);
        check("parse max", CoinStore.parseAmount("1000000") == 1_000_000);
        check("refuse zero", CoinStore.parseAmount("0") == -1);
        check("refuse negative", CoinStore.parseAmount("-5") == -1);
        check("refuse over max", CoinStore.parseAmount("1000001") == -1);
        check("refuse decimals", CoinStore.parseAmount("2.5") == -1);
        check("refuse huge", CoinStore.parseAmount("99999999999999999999") == -1);
        check("refuse text", CoinStore.parseAmount("abc") == -1 && CoinStore.parseAmount(null) == -1);
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
