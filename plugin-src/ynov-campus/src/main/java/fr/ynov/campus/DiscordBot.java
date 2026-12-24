package fr.ynov.campus;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The server's Discord bot: posts announcements in one channel and answers /classement and /joueurs.
 * All state is touched on the single "ynov-bot" thread. The token is never logged.
 */
final class DiscordBot implements AutoCloseable {

    private static final String API = "https://discord.com/api/v10";

    private final String token, guild, channel;
    private final Function<String, String> answer;
    private final Consumer<String> log;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ynov-bot");
        t.setDaemon(true);
        return t;
    });

    private WebSocket socket;
    private ScheduledFuture<?> heartbeat;
    private Integer sequence;
    private boolean acked, registered;
    private int failures, generation;
    private volatile boolean running = true;

    private String logsChannel;
    private final ArrayBlockingQueue<String> logLines = new ArrayBlockingQueue<>(500);

    DiscordBot(String token, String guild, String channel, Function<String, String> answer, Consumer<String> log) {
        this.token = token;
        this.guild = guild;
        this.channel = channel;
        this.answer = answer;
        this.log = log;
        io.execute(this::connect);
    }

    /** Join and leave lines for the staff channel, grouped every 5 seconds to stay under Discord's rate limit. */
    void logTo(String target) {
        logsChannel = target;
        io.scheduleWithFixedDelay(this::flushLogs, 5, 5, TimeUnit.SECONDS);
    }

    void log(String line) {
        if (running) logLines.offer(line);
    }

    private void flushLogs() {
        StringBuilder block = new StringBuilder();
        String next;
        while ((next = logLines.peek()) != null && block.length() + next.length() < 1800) {
            block.append(logLines.poll()).append('\n');
        }
        if (!block.isEmpty()) call("POST", "/channels/" + logsChannel + "/messages", message(block.toString()));
    }

    /** Posts in the announcement channel (text already escaped where needed). Never blocks, never pings anyone. */
    void send(String content) {
        if (running) io.execute(() -> call("POST", "/channels/" + channel + "/messages", message(content)));
    }

    private static JsonObject message(String content) {
        JsonObject body = new JsonObject();
        body.addProperty("content", content.length() > 1900 ? content.substring(0, 1900) + "…" : content);
        JsonObject mentions = new JsonObject();
        mentions.add("parse", new JsonArray());
        body.add("allowed_mentions", mentions);
        return body;
    }

    private void call(String method, String path, Object body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(API + path)).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bot " + token)
                .header("User-Agent", "DiscordBot (ynov-campus, 1.0)")
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body.toString())).build();
        try {
            int code = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (code >= 300) log.accept("Discord bot: request refused (HTTP " + code + ")"
                    + (code == 403 ? ", check the bot's access to the channel" : ""));
        } catch (java.io.IOException e) {
            log.accept("Discord unreachable: " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void connect() {
        if (!running) return;
        int mine = ++generation;
        sequence = null;
        http.newWebSocketBuilder().buildAsync(URI.create("wss://gateway.discord.gg/?v=10&encoding=json"), new Gateway(mine))
                .whenComplete((ws, error) -> io.execute(() -> {
                    if (error != null) reconnect(mine);
                    else if (mine == generation && running) socket = ws;
                    else ws.abort();
                }));
    }

    private void reconnect(int from) {
        if (!running || from != generation) return; // already being replaced
        generation++;
        if (heartbeat != null) heartbeat.cancel(false);
        if (socket != null) socket.abort();
        socket = null;
        io.schedule(this::connect, Math.min(300, 5L << Math.min(failures++, 6)), TimeUnit.SECONDS);
    }

    private void write(WebSocket ws, int op, Object data) {
        JsonObject out = new JsonObject();
        out.addProperty("op", op);
        out.add("d", data instanceof JsonObject o ? o
                : data == null ? com.google.gson.JsonNull.INSTANCE : new com.google.gson.JsonPrimitive((Number) data));
        ws.sendText(out.toString(), true);
    }

    private void beat(WebSocket ws, int mine) {
        if (mine != generation) return;
        if (!acked) {
            reconnect(mine);
            return;
        }
        acked = false;
        write(ws, 1, sequence);
    }

    private void receive(WebSocket ws, int mine, String text) {
        if (mine != generation) return;
        JsonObject in = JsonParser.parseString(text).getAsJsonObject();
        if (in.has("s") && !in.get("s").isJsonNull()) sequence = in.get("s").getAsInt();
        switch (in.get("op").getAsInt()) {
            case 10 -> { // hello
                long every = in.getAsJsonObject("d").get("heartbeat_interval").getAsLong();
                acked = true;
                heartbeat = io.scheduleAtFixedRate(() -> beat(ws, mine), every / 2, every, TimeUnit.MILLISECONDS);
                JsonObject properties = new JsonObject();
                properties.addProperty("os", "linux");
                properties.addProperty("browser", "ynov-campus");
                properties.addProperty("device", "ynov-campus");
                JsonObject identify = new JsonObject();
                identify.addProperty("token", token);
                identify.addProperty("intents", 0); // slash commands need none
                identify.add("properties", properties);
                write(ws, 2, identify);
            }
            case 11 -> acked = true;
            case 1 -> write(ws, 1, sequence);
            case 7, 9 -> reconnect(mine);
            case 0 -> dispatch(in.get("t").getAsString(), in.getAsJsonObject("d"));
            default -> { }
        }
    }

    private void dispatch(String type, JsonObject d) {
        if (type.equals("READY")) {
            failures = 0;
            log.accept("Discord bot connected");
            if (!registered) {
                registered = true;
                JsonArray commands = new JsonArray();
                commands.add(command("classement", "Le classement des campus"));
                commands.add(command("joueurs", "Qui est connecté sur le serveur Minecraft"));
                call("PUT", "/applications/" + d.getAsJsonObject("application").get("id").getAsString()
                        + "/guilds/" + guild + "/commands", commands);
            }
        } else if (type.equals("INTERACTION_CREATE") && d.get("type").getAsInt() == 2) {
            String reply = answer.apply(d.getAsJsonObject("data").get("name").getAsString());
            JsonObject body = new JsonObject();
            body.addProperty("type", 4);
            body.add("data", message(reply));
            call("POST", "/interactions/" + d.get("id").getAsString() + "/" + d.get("token").getAsString()
                    + "/callback", body);
        }
    }

    private static JsonObject command(String name, String description) {
        JsonObject c = new JsonObject();
        c.addProperty("name", name);
        c.addProperty("description", description);
        return c;
    }

    private final class Gateway implements WebSocket.Listener {
        private final int mine;
        private final StringBuilder buffer = new StringBuilder();

        Gateway(int mine) {
            this.mine = mine;
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String text = buffer.toString();
                buffer.setLength(0);
                io.execute(() -> {
                    try {
                        receive(ws, mine, text);
                    } catch (RuntimeException e) {
                        log.accept("Discord bot: unreadable message (" + e.getClass().getSimpleName() + ")");
                    }
                });
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
            io.execute(() -> {
                if (mine != generation) return;
                if (code == 4004) {
                    log.accept("Discord bot: the token was refused. Bot disabled");
                    close();
                } else reconnect(mine);
            });
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            io.execute(() -> reconnect(mine));
        }
    }

    @Override
    public void close() {
        running = false;
        if (socket != null) socket.abort();
        io.shutdownNow();
    }
}
