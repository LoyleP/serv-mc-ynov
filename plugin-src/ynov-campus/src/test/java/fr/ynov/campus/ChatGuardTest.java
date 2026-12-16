package fr.ynov.campus;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import fr.ynov.campus.ChatGuard.Verdict;

/** Tests for the chat flood protection. Run with ./test.sh. */
public final class ChatGuardTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) {
        AtomicLong now = new AtomicLong(0);
        ChatGuard guard = new ChatGuard(new ChatGuard.Settings(5, 10_000, 30_000, 2, 30_000), now::get);
        UUID spammer = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        boolean allOk = true;
        for (int i = 0; i < 5; i++) {
            allOk &= guard.check(spammer, "message " + i) == Verdict.OK;
            now.addAndGet(500);
        }
        check("normal chatting allowed", allOk);
        check("6th message in 10 s mutes", guard.check(spammer, "again") == Verdict.TOO_FAST);
        check("muted player is blocked", guard.check(spammer, "hello?") == Verdict.MUTED);
        check("mute time shown", guard.mutedSecondsLeft(spammer) == 30);
        check("other players unaffected", guard.check(other, "hi") == Verdict.OK);
        guard.forget(spammer);
        check("reconnecting does not lift the mute", guard.check(spammer, "back") == Verdict.MUTED);
        now.addAndGet(30_001);
        check("mute ends", guard.check(spammer, "sorry") == Verdict.OK);

        now.addAndGet(20_000);
        check("same message twice allowed", guard.check(other, "Venez à Lyon !") == Verdict.OK
                && guard.check(other, "venez   à LYON !") == Verdict.OK);
        check("third identical message blocked (case and spaces ignored)",
                guard.check(other, "VENEZ À LYON !") == Verdict.REPEATED);
        check("a different message goes through", guard.check(other, "gg") == Verdict.OK);
        now.addAndGet(31_000);
        check("repeat allowed again after the window", guard.check(other, "gg") == Verdict.OK);

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
