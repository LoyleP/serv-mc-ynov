package fr.ynov.campus;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends a few game moments (boss kills, inter-campus events) to a Discord channel through a webhook. Chat is never
 * relayed. One background thread, a bounded queue and a pause between messages: a burst of events can never block
 * the game or get the webhook banned by Discord. No Bukkit code here, so it can be unit tested.
 */
final class DiscordWebhook implements AutoCloseable {

    static final String ENV = "YNOV_DISCORD_WEBHOOK";
    private static final Set<String> HOSTS = Set.of("discord.com", "discordapp.com", "ptb.discord.com",
            "canary.discord.com");
    private static final Pattern MARKDOWN = Pattern.compile("([\\\\*_~`|>#\\[\\]()<:-])");
    private static final Pattern RETRY_AFTER = Pattern.compile("\"retry_after\"\\s*:\\s*([0-9.]+)");

    private final URI uri;
    private final String username;
    private final Consumer<String> log;
    private final BlockingQueue<String> queue = new ArrayBlockingQueue<>(50);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final Thread worker;
    private volatile boolean running = true;

    /** Use fromEnv; package-private only so the tests can point it at a local server. */
    DiscordWebhook(URI uri, String username, Consumer<String> log) {
        this.uri = uri;
        this.username = username;
        this.log = log;
        this.worker = new Thread(this::run, "ynov-discord");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    /**
     * The webhook from the environment, or null when it is not set or not a Discord webhook URL (the reason is
     * logged, never the URL itself: it is a secret that lets anyone post in the channel).
     */
    static DiscordWebhook fromEnv(String value, String username, Consumer<String> log) {
        if (value == null || value.isBlank()) return null;
        URI uri = validate(value.trim());
        if (uri == null) {
            log.accept(ENV + " is not a Discord webhook URL (https://discord.com/api/webhooks/...): Discord disabled");
            return null;
        }
        return new DiscordWebhook(uri, username, log);
    }

    /** The URL if it is an HTTPS Discord webhook, else null. */
    static URI validate(String value) {
        try {
            URI uri = new URI(value);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getQuery() != null
                    || uri.getFragment() != null) {
                return null;
            }
            if (!HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT))) return null;
            return uri.getPath() != null && uri.getPath().matches("/api/webhooks/[0-9]{5,25}/[A-Za-z0-9_-]{20,100}")
                    ? uri : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Text shown as typed: Discord formatting characters are escaped. */
    static String escape(String text) {
        return MARKDOWN.matcher(text).replaceAll(Matcher.quoteReplacement("\\") + "$1").replace("@", "@​");
    }

    /** The JSON sent to Discord. allowed_mentions is empty: a message can never ping anyone, @everyone included. */
    static String payload(String username, String content) {
        String text = content.length() > 1900 ? content.substring(0, 1900) + "…" : content;
        return "{\"username\":" + StatsJson.str(username) + ",\"content\":" + StatsJson.str(text)
                + ",\"allowed_mentions\":{\"parse\":[]}}";
    }

    /** Queues a message (already escaped where needed). Never blocks: when the queue is full the message is dropped. */
    void send(String content) {
        if (running && !queue.offer(content)) log.accept("Discord queue full: message dropped");
    }

    private void run() {
        while (running) {
            String content;
            try {
                content = queue.poll(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                return;
            }
            if (content == null) continue;
            try {
                post(content, 0);
                Thread.sleep(2500); // Discord allows about 30 messages a minute per webhook
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void post(String content, int attempt) throws InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload(username, content))).build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            int code = response.statusCode();
            if (code == 429 && attempt < 3) {
                Matcher m = RETRY_AFTER.matcher(response.body());
                double seconds = m.find() ? Double.parseDouble(m.group(1)) : 5;
                Thread.sleep((long) (Math.min(seconds, 60) * 1000) + 250);
                post(content, attempt + 1);
            } else if (code == 401 || code == 404) {
                log.accept("Discord webhook refused (" + code + "): it was deleted or the token is wrong. Discord disabled");
                running = false;
            } else if (code >= 300) {
                log.accept("Discord message not sent (HTTP " + code + ")");
            }
        } catch (java.io.IOException e) {
            log.accept("Discord unreachable: " + e.getClass().getSimpleName());
        }
    }

    @Override
    public void close() {
        running = false;
        worker.interrupt();
    }
}
