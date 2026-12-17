package fr.ynov.campus;

import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicLong;

/** Tests for the Bukkit-free parts of moderation: durations and rate limits. Run with ./test.sh. */
public final class ModerationTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        check("minutes", Durations.parse("30m") == 30 * 60_000L);
        check("combined", Durations.parse("1d12h") == 36 * 3_600_000L);
        check("french day letter", Durations.parse("3j") == 3 * 86_400_000L);
        check("weeks", Durations.parse("2w") == 14 * 86_400_000L);
        check("permanent", Durations.parse("perm") == Durations.PERMANENT);
        check("garbage refused", Durations.parse("abc") == 0 && Durations.parse("10") == 0 && Durations.parse("") == 0);
        check("junk between parts refused", Durations.parse("1d x 2h") == 0 && Durations.parse("1d-2h") == 0);
        check("more than a year refused", Durations.parse("400d") == 0);
        check("zero refused", Durations.parse("0m") == 0);
        check("huge number does not overflow", Durations.parse("9999w9999w") == 0);
        check("human days", Durations.human(Durations.parse("2d3h")).equals("2 j 3 h"));
        check("human minutes", Durations.human(Durations.parse("45m")).equals("45 min"));
        check("until permanent", Durations.until(null, ZoneId.of("Europe/Paris")).equals("définitif"));
        check("until date", Durations.until(0L, ZoneId.of("Europe/Paris")).equals("jusqu'au 01/01/1970 à 01:00"));

        AtomicLong now = new AtomicLong(0);
        RateLimiter reports = new RateLimiter(3, 3_600_000L, 60_000L, now::get);
        check("first report allowed", reports.tryAcquire("alice") == 0);
        check("second within a minute refused", reports.tryAcquire("alice") == 60_000L);
        check("other player not affected", reports.tryAcquire("bob") == 0);
        now.addAndGet(60_000);
        reports.tryAcquire("alice");
        now.addAndGet(60_000);
        reports.tryAcquire("alice");
        now.addAndGet(60_000);
        long wait = reports.tryAcquire("alice");
        check("hourly maximum", wait == 3_600_000L - 180_000L);
        now.addAndGet(wait);
        check("allowed again after the window", reports.tryAcquire("alice") == 0);
        now.addAndGet(60_000);
        reports.tryAcquire("carol");
        reports.undo("carol");
        check("undo frees the cooldown", reports.tryAcquire("carol") == 0);

        // Player text
        check("control chars removed", PlayerText.clean("a\u0000b\nc\td", 50).equals("a b c d"));
        check("right-to-left override removed", !PlayerText.clean("abc\u202Efed", 50).contains("\u202E"));
        check("zero-width space removed", PlayerText.clean("a\u200Bb", 50).equals("a b"));
        check("spaces collapsed and trimmed", PlayerText.clean("  a    b  ", 50).equals("a b"));
        check("capped", PlayerText.clean("x".repeat(500), 200).length() == 200);
        String emoji = "a".repeat(9) + "\uD83D\uDE00";
        check("cap never splits a character", PlayerText.clean(emoji + "zz", 10).equals(emoji));

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
