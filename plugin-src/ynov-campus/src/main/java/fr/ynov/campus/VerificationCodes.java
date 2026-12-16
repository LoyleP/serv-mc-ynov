package fr.ynov.campus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * One-time e-mail codes that prove a player owns a school address. No Bukkit code here, so it can be unit tested.
 * Codes are kept hashed, expire, allow a few attempts, and sending is rate limited per player, per address and
 * globally (an attacker with many Minecraft accounts must not be able to flood a student's inbox or our SMTP account).
 */
final class VerificationCodes {

    enum Issue { OK, BAD_EMAIL, BAD_DOMAIN, PLAYER_COOLDOWN, PLAYER_LIMIT, EMAIL_LIMIT, GLOBAL_LIMIT }

    enum Check { OK, NO_CODE, EXPIRED, WRONG, LOCKED }

    record Issued(Issue status, String code, long waitSeconds) {}

    record Checked(Check status, String email, int attemptsLeft) {}

    record Limits(long codeTtlMs, int maxAttempts, long resendCooldownMs, int maxPerPlayerPerHour,
                  int maxPerEmailPerHour, int maxGlobalPerMinute) {}

    private record Pending(String email, byte[] codeHash, long expires, int attempts) {}

    private static final Pattern EMAIL = Pattern.compile("^[a-z0-9._%+-]{1,64}@[a-z0-9-]+(\\.[a-z0-9-]+)+$");
    private static final long HOUR = 3_600_000L;
    private static final long MINUTE = 60_000L;

    private final SecureRandom random = new SecureRandom();
    private final Set<String> domains = new HashSet<>();
    private final Limits limits;
    private final LongSupplier clock;
    private final Map<UUID, Pending> pending = new HashMap<>();
    private final Map<UUID, Deque<Long>> sentByPlayer = new HashMap<>();
    private final Map<String, Deque<Long>> sentByEmail = new HashMap<>();
    private final Deque<Long> sentGlobal = new ArrayDeque<>();

    VerificationCodes(Collection<String> allowedDomains, Limits limits, LongSupplier clock) {
        for (String d : allowedDomains) domains.add(d.trim().toLowerCase(Locale.ROOT));
        this.limits = limits;
        this.clock = clock;
    }

    /** Lower-cased, trimmed address, or null when it is not a plain e-mail address (no spaces, CR or LF...). */
    static String normalize(String email) {
        if (email == null) return null;
        String e = email.trim().toLowerCase(Locale.ROOT);
        return e.length() <= 254 && EMAIL.matcher(e).matches() ? e : null;
    }

    /** SHA-256 of the normalized address: the database keeps this, never the address itself. */
    static String hashEmail(String normalizedEmail) {
        StringBuilder sb = new StringBuilder();
        for (byte b : sha256(normalizedEmail)) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    boolean domainAllowed(String normalizedEmail) {
        return domains.contains(normalizedEmail.substring(normalizedEmail.indexOf('@') + 1));
    }

    /** Creates a code for this player and address, replacing any previous one. The caller e-mails it. */
    synchronized Issued issue(UUID player, String rawEmail) {
        String email = normalize(rawEmail);
        if (email == null) return new Issued(Issue.BAD_EMAIL, null, 0);
        if (!domainAllowed(email)) return new Issued(Issue.BAD_DOMAIN, null, 0);
        long now = clock.getAsLong();
        if (sentByPlayer.size() + sentByEmail.size() + pending.size() > 2000) purge(now);
        Deque<Long> byPlayer = window(sentByPlayer.computeIfAbsent(player, k -> new ArrayDeque<>()), now - HOUR);
        Deque<Long> byEmail = window(sentByEmail.computeIfAbsent(email, k -> new ArrayDeque<>()), now - HOUR);
        window(sentGlobal, now - MINUTE);
        if (!byPlayer.isEmpty() && now - byPlayer.peekLast() < limits.resendCooldownMs()) {
            return new Issued(Issue.PLAYER_COOLDOWN, null,
                    (limits.resendCooldownMs() - (now - byPlayer.peekLast()) + 999) / 1000);
        }
        if (byPlayer.size() >= limits.maxPerPlayerPerHour()) {
            return new Issued(Issue.PLAYER_LIMIT, null, (byPlayer.peekFirst() + HOUR - now + 999) / 1000);
        }
        if (byEmail.size() >= limits.maxPerEmailPerHour()) {
            return new Issued(Issue.EMAIL_LIMIT, null, (byEmail.peekFirst() + HOUR - now + 999) / 1000);
        }
        if (sentGlobal.size() >= limits.maxGlobalPerMinute()) {
            return new Issued(Issue.GLOBAL_LIMIT, null, (sentGlobal.peekFirst() + MINUTE - now + 999) / 1000);
        }
        String code = String.format("%06d", random.nextInt(1_000_000));
        pending.put(player, new Pending(email, sha256(code), now + limits.codeTtlMs(), 0));
        byPlayer.addLast(now);
        byEmail.addLast(now);
        sentGlobal.addLast(now);
        return new Issued(Issue.OK, code, 0);
    }

    /** Drops the code when the e-mail could not be sent, so the player is not told to wait for nothing. */
    synchronized void cancel(UUID player) {
        pending.remove(player);
    }

    synchronized Checked check(UUID player, String code) {
        Pending p = pending.get(player);
        if (p == null) return new Checked(Check.NO_CODE, null, 0);
        if (clock.getAsLong() > p.expires()) {
            pending.remove(player);
            return new Checked(Check.EXPIRED, null, 0);
        }
        if (MessageDigest.isEqual(p.codeHash(), sha256(code == null ? "" : code.trim()))) {
            pending.remove(player);
            return new Checked(Check.OK, p.email(), 0);
        }
        int attempts = p.attempts() + 1;
        if (attempts >= limits.maxAttempts()) {
            pending.remove(player);
            return new Checked(Check.LOCKED, null, 0);
        }
        pending.put(player, new Pending(p.email(), p.codeHash(), p.expires(), attempts));
        return new Checked(Check.WRONG, null, limits.maxAttempts() - attempts);
    }

    /** Forgets expired codes and rate-limit history older than an hour, so memory stays bounded. */
    private void purge(long now) {
        pending.values().removeIf(p -> now > p.expires());
        sentByPlayer.values().removeIf(d -> window(d, now - HOUR).isEmpty());
        sentByEmail.values().removeIf(d -> window(d, now - HOUR).isEmpty());
    }

    private static Deque<Long> window(Deque<Long> times, long since) {
        while (!times.isEmpty() && times.peekFirst() < since) times.pollFirst();
        return times;
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
