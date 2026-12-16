package fr.ynov.campus;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Tests for the Bukkit-free part of the student verification (codes, limits, SMTP).
 * No dependency needed: ./test.sh (only needs a JDK 17+).
 */
public final class VerificationTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) throws Exception {
        AtomicLong now = new AtomicLong(1_000_000_000L);
        VerificationCodes.Limits limits = new VerificationCodes.Limits(15 * 60_000L, 3, 60_000L, 3, 3, 30);
        VerificationCodes codes = new VerificationCodes(List.of("ynov.com"), limits, now::get);
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        check("normalizes case and spaces", "jean.dupont@ynov.com".equals(VerificationCodes.normalize("  Jean.Dupont@YNOV.com ")));
        check("rejects CR/LF (header injection)", VerificationCodes.normalize("a@ynov.com\r\nBcc: x@evil.com") == null);
        check("rejects missing domain", VerificationCodes.normalize("jean@") == null);
        check("rejects spaces", VerificationCodes.normalize("jean dupont@ynov.com") == null);
        check("other domain refused", codes.issue(alice, "jean@gmail.com").status() == VerificationCodes.Issue.BAD_DOMAIN);
        check("look-alike subdomain refused", codes.issue(alice, "jean@ynov.com.evil.fr").status() == VerificationCodes.Issue.BAD_DOMAIN);
        check("same hash for same address", VerificationCodes.hashEmail("a@ynov.com").equals(VerificationCodes.hashEmail("a@ynov.com")));

        VerificationCodes.Issued first = codes.issue(alice, "Alice.Martin@ynov.com");
        check("code issued", first.status() == VerificationCodes.Issue.OK && first.code().matches("\\d{6}"));
        check("resend cooldown", codes.issue(alice, "alice.martin@ynov.com").status() == VerificationCodes.Issue.PLAYER_COOLDOWN);
        check("another player's code is not valid for me", codes.check(bob, first.code()).status() == VerificationCodes.Check.NO_CODE);
        String wrong = first.code().equals("000000") ? "111111" : "000000";
        VerificationCodes.Checked w = codes.check(alice, wrong);
        check("wrong code counted", w.status() == VerificationCodes.Check.WRONG && w.attemptsLeft() == 2);
        VerificationCodes.Checked ok = codes.check(alice, " " + first.code() + " ");
        check("right code accepted, gives normalized address", ok.status() == VerificationCodes.Check.OK
                && "alice.martin@ynov.com".equals(ok.email()));
        check("code is single use", codes.check(alice, first.code()).status() == VerificationCodes.Check.NO_CODE);

        now.addAndGet(61_000);
        VerificationCodes.Issued second = codes.issue(alice, "alice.martin@ynov.com");
        String bad = second.code().equals("000000") ? "111111" : "000000";
        codes.check(alice, bad);
        codes.check(alice, bad);
        check("locked after max attempts", codes.check(alice, bad).status() == VerificationCodes.Check.LOCKED);
        check("locked code is gone", codes.check(alice, second.code()).status() == VerificationCodes.Check.NO_CODE);

        now.addAndGet(61_000);
        VerificationCodes.Issued third = codes.issue(alice, "alice.martin@ynov.com");
        now.addAndGet(61_000);
        check("hourly limit per player", codes.issue(alice, "alice.martin@ynov.com").status() == VerificationCodes.Issue.PLAYER_LIMIT);
        now.addAndGet(15 * 60_000L);
        check("code expires", codes.check(alice, third.code()).status() == VerificationCodes.Check.EXPIRED);

        // Inbox flooding: three other accounts target the same student address.
        for (int i = 0; i < 3; i++) codes.issue(UUID.randomUUID(), "victim@ynov.com");
        check("hourly limit per address", codes.issue(UUID.randomUUID(), "victim@ynov.com").status() == VerificationCodes.Issue.EMAIL_LIMIT);
        int global = 0;
        for (int i = 0; i < 40; i++) {
            if (codes.issue(UUID.randomUUID(), "s" + i + "@ynov.com").status() == VerificationCodes.Issue.GLOBAL_LIMIT) global++;
        }
        check("global limit per minute", global > 0);

        smtp();
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** Fake SMTP server on localhost: checks the conversation and the message the Mailer sends. */
    private static void smtp() throws Exception {
        StringBuilder received = new StringBuilder();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                    OutputStream out = s.getOutputStream();
                    out.write("220 fake\r\n".getBytes());
                    boolean data = false;
                    String line;
                    while ((line = in.readLine()) != null) {
                        received.append(line).append('\n');
                        String reply;
                        if (data) {
                            if (!line.equals(".")) continue;
                            data = false;
                            reply = "250 queued";
                        } else if (line.startsWith("EHLO")) reply = "250-fake\r\n250 8BITMIME";
                        else if (line.equals("DATA")) { data = true; reply = "354 go"; }
                        else if (line.equals("QUIT")) { out.write("221 bye\r\n".getBytes()); break; }
                        else reply = "250 ok";
                        out.write((reply + "\r\n").getBytes());
                    }
                } catch (Exception e) {
                    received.append("SERVER ERROR ").append(e);
                }
            });
            t.start();
            Mailer mailer = new Mailer(new Mailer.Settings("127.0.0.1", server.getLocalPort(), "none", "", "",
                    "minecraft@example.org", "Serveur Minecraft Ynov"));
            mailer.send("alice.martin@ynov.com", "Ton code : 123456", "Bonjour Alice,\nTon code est 123456.\n");
            t.join(5000);
        }
        String r = received.toString();
        check("SMTP envelope", r.contains("MAIL FROM:<minecraft@example.org>") && r.contains("RCPT TO:<alice.martin@ynov.com>"));
        String body = r.substring(r.indexOf("\n\n") + 2, r.lastIndexOf("\n.\n")).replace("\n", "");
        check("SMTP body decodes with accents", new String(Base64.getDecoder().decode(body), StandardCharsets.UTF_8)
                .contains("Ton code est 123456."));
        check("subject is encoded", r.contains("Subject: =?UTF-8?B?"));

        boolean refused = false;
        try (ServerSocket server = new ServerSocket(0)) {
            Thread t = new Thread(() -> {
                try (Socket s = server.accept()) {
                    BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream()));
                    s.getOutputStream().write("220 fake\r\n".getBytes());
                    in.readLine();
                    s.getOutputStream().write("250 ok\r\n".getBytes());
                    String next = in.readLine();
                    if (next != null && next.startsWith("AUTH")) received.append("PASSWORD LEAKED");
                } catch (Exception ignored) {
                    // client hung up, as expected
                }
            });
            t.start();
            Mailer withLogin = new Mailer(new Mailer.Settings("127.0.0.1", server.getLocalPort(), "none", "user", "secret",
                    "minecraft@example.org", "x"));
            try {
                withLogin.send("a@ynov.com", "s", "b");
            } catch (java.io.IOException e) {
                refused = e.getMessage().contains("without TLS");
            }
            t.join(5000);
        }
        check("password never sent without TLS", refused && !received.toString().contains("PASSWORD LEAKED"));
    }
}
