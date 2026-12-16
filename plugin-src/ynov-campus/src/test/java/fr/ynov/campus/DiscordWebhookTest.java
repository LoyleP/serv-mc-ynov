package fr.ynov.campus;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;

/** Tests for the Discord bridge. Run with ./test.sh. */
public final class DiscordWebhookTest {

    private static int failures;

    private static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS" : "FAIL") + " - " + name);
        if (!ok) failures++;
    }

    public static void main(String[] args) throws Exception {
        String good = "https://discord.com/api/webhooks/123456789012345678/abcdefghijklmnopqrstuvwxyz_ABC-123";
        check("real webhook accepted", DiscordWebhook.validate(good) != null);
        check("http refused", DiscordWebhook.validate(good.replace("https", "http")) == null);
        check("other host refused", DiscordWebhook.validate(good.replace("discord.com", "evil.example")) == null);
        check("look-alike host refused", DiscordWebhook.validate(good.replace("discord.com", "discord.com.evil.example")) == null);
        check("user info refused", DiscordWebhook.validate(good.replace("https://", "https://x@")) == null);
        check("other path refused", DiscordWebhook.validate("https://discord.com/api/users/@me") == null);
        check("query refused", DiscordWebhook.validate(good + "?wait=true") == null);
        check("garbage refused", DiscordWebhook.validate("not a url") == null);
        List<String> logs = new CopyOnWriteArrayList<>();
        check("unset means disabled", DiscordWebhook.fromEnv("", "x", logs::add) == null && logs.isEmpty());
        check("bad URL disabled, URL not logged", DiscordWebhook.fromEnv("https://evil.example/hook", "x", logs::add) == null
                && logs.size() == 1 && !logs.get(0).contains("evil"));

        check("markdown escaped", DiscordWebhook.escape("**gras** _x_ `c`").equals("\\*\\*gras\\*\\* \\_x\\_ \\`c\\`"));
        check("links and mentions broken", !DiscordWebhook.escape("[a](https://x) <@123> @everyone").contains("](")
                && !DiscordWebhook.escape("@everyone").equals("@everyone"));
        String payload = DiscordWebhook.payload("Ynov", "salut \"toi\"");
        check("payload never pings", payload.contains("\"allowed_mentions\":{\"parse\":[]}"));
        check("payload escaped", payload.contains("\"content\":\"salut \\\"toi\\\"\""));
        check("long message cut", DiscordWebhook.payload("Y", "a".repeat(5000)).length() < 2100);

        // A local fake Discord: first answer "too many requests", then OK.
        AtomicInteger calls = new AtomicInteger();
        List<String> bodies = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = calls.incrementAndGet() == 1 ? "{\"retry_after\": 0.2}".getBytes() : new byte[0];
            ex.sendResponseHeaders(calls.get() == 1 ? 429 : 204, body.length == 0 ? -1 : body.length);
            if (body.length > 0) ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        DiscordWebhook hook = new DiscordWebhook(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"),
                "Ynov", logs::add);
        hook.send("Lyon a vaincu l'Ender Dragon");
        for (int i = 0; i < 50 && calls.get() < 2; i++) Thread.sleep(100);
        check("retried after 429", calls.get() == 2 && bodies.get(1).contains("Ender Dragon"));
        for (int i = 0; i < 60; i++) hook.send("spam " + i);
        check("burst dropped, not blocking", logs.stream().anyMatch(l -> l.contains("queue full")));
        hook.close();
        server.stop(0);

        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures > 0) System.exit(1);
    }
}
