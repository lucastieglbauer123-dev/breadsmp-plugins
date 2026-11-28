package com.breadsmp.breadbridge;

import com.breadsmp.common.Text;
import com.breadsmp.common.YamlStore;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import io.papermc.paper.event.player.AsyncChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * BreadSMP's outbound-only Paper bridge. It handles account linking, chat relay,
 * and server status without exposing an inbound port on the Minecraft server.
 */
public final class BreadBridgePlugin extends JavaPlugin implements Listener, TabExecutor {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Long> warningTimes = new ConcurrentHashMap<>();
    private final AtomicBoolean polling = new AtomicBoolean(false);
    private YamlStore store;
    private volatile long cursor;

    @Override public void onEnable() {
        saveDefaultConfig();
        store = new YamlStore(this, "data.yml");
        cursor = store.data().getLong("bridge.cursor", 0L);
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("bbridge") != null) getCommand("bbridge").setExecutor(this);
        long pollTicks = Math.max(20L, getConfig().getLong("bridge.poll-ticks", 40L));
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::pollEvents, pollTicks, pollTicks);
        long heartbeatTicks = Math.max(100L, getConfig().getLong("bridge.heartbeat-ticks", 200L));
        Bukkit.getScheduler().runTaskTimer(this, this::sendHeartbeat, 20L, heartbeatTicks);
        if (!configured()) getLogger().warning("Bridge is not connected. Configure bridge.base-url and a matching 32+ byte bridge.secret.");
        getLogger().info("BreadSMP bridge loaded for Paper " + Bukkit.getMinecraftVersion() + ".");
    }

    @Override public void onDisable() {
        if (store != null) {
            store.data().set("bridge.cursor", cursor);
            store.save();
        }
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (isVerified(player.getUniqueId())) return;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (player.isOnline() && !isVerified(player.getUniqueId())) sendVerification(player);
        }, 20L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        if (!configured()) return;
        String message = PlainTextComponentSerializer.plainText().serialize(event.message()).replace('\n', ' ').replace('\r', ' ');
        if (message.isBlank()) return;
        postJson("/bridge/chat", "{\"uuid\":\"" + json(event.getPlayer().getUniqueId()) + "\",\"playerName\":\"" + json(event.getPlayer().getName()) + "\",\"message\":\"" + json(message) + "\"}");
    }

    private void sendVerification(Player player) {
        String code = createCode();
        long expiresAt = System.currentTimeMillis() + Math.max(60L, getConfig().getLong("verification.code-expiry-seconds", 900L)) * 1000L;
        String body = "{\"uuid\":\"" + json(player.getUniqueId()) + "\",\"playerName\":\"" + json(player.getName()) + "\",\"code\":\"" + json(code) + "\",\"expiresAt\":" + expiresAt + "}";
        postJson("/bridge/pending", body).thenAccept(accepted -> Bukkit.getScheduler().runTask(this, () -> {
            if (!player.isOnline()) return;
            if (!accepted) {
                Text.send(player, "<red>Verification is temporarily unavailable. Please try again in a moment.", Map.of());
                return;
            }
            String invite = getConfig().getString("bridge.invite-url", "https://discord.gg/Ynzgauq5rj");
            Text.send(player, "<gradient:#cbed57:#f5d76e><bold>🍞 BreadSMP verification</bold></gradient>", Map.of());
            Text.send(player, "<gray>Join Discord: <click:open_url:'" + invite + "'><underlined>" + invite + "</underlined></click>", Map.of());
            Text.send(player, "<gray>In Discord, click <white>Verify Minecraft Account</white> and enter this one-time code:", Map.of());
            Text.send(player, "<yellow><bold>" + code + "</bold></yellow> <gray>(expires in " + formatSeconds((expiresAt - System.currentTimeMillis()) / 1000L) + ")", Map.of());
            long kickDelay = getConfig().getLong("verification.kick-after-seconds", 120L);
            if (getConfig().getBoolean("verification.enforce", true) && kickDelay > 0) Bukkit.getScheduler().runTaskLater(this, () -> {
                if (player.isOnline() && !isVerified(player.getUniqueId())) player.kick(Text.component("<red>Verify in the BreadSMP Discord before playing.", Map.of()));
            }, kickDelay * 20L);
        })).exceptionally(error -> {
                bridgeWarning("verification", "Could not confirm a verification code with the bot: " + error.getMessage());
            return null;
        });
    }

    private boolean isVerified(UUID uuid) { return store.data().getBoolean("links." + uuid + ".verified", false); }

    private void pollEvents() {
        if (!configured() || !polling.compareAndSet(false, true)) return;
        String path = "/bridge/events?cursor=" + cursor;
        String url = baseUrl() + path;
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("x-bread-signature", sign(path))
                    .GET()
                    .build();
        } catch (RuntimeException exception) {
            polling.set(false);
                bridgeWarning("poll-prepare", "Bridge event poll could not be prepared: " + exception.getMessage());
            return;
        }
        http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).whenComplete((response, error) -> {
            if (error != null) {
                polling.set(false);
                bridgeWarning("poll", "Bridge event poll failed: " + error.getMessage());
                return;
            }
            if (response.statusCode() != 200) {
                polling.set(false);
                bridgeWarning("poll-http", "Bridge event poll returned HTTP " + response.statusCode());
                return;
            }
            PollBatch batch;
            try {
                batch = parseEventFeed(response.body());
            } catch (RuntimeException exception) {
                polling.set(false);
                bridgeWarning("poll-parse", "Bridge event poll returned malformed data: " + exception.getMessage());
                return;
            }
            try {
                Bukkit.getScheduler().runTask(this, () -> {
                    try {
                        for (BridgeEvent event : batch.events()) applyBridgeEvent(event);
                        if (batch.nextCursor() > cursor) {
                            cursor = batch.nextCursor();
                            store.data().set("bridge.cursor", cursor);
                            store.save();
                        }
                    } finally {
                        polling.set(false);
                    }
                });
            } catch (RuntimeException exception) {
                polling.set(false);
                bridgeWarning("poll-schedule", "Could not schedule bridge events on the server thread: " + exception.getMessage());
            }
        });
    }

    private PollBatch parseEventFeed(String body) {
        long nextCursor = cursor;
        List<BridgeEvent> events = new ArrayList<>();
        for (String line : body.split("\\R")) {
            if (line.startsWith("nextCursor\t")) {
                try { nextCursor = Math.max(nextCursor, Long.parseLong(line.substring("nextCursor\t".length()).trim())); }
                catch (NumberFormatException ignored) { }
                continue;
            }
            String[] parts = line.split("\\t", -1);
            if (parts.length < 3 || !parts[0].equals("event")) continue;
            Map<String, String> fields = new HashMap<>();
            for (int i = 3; i < parts.length; i++) {
                int equals = parts[i].indexOf('=');
                if (equals <= 0) continue;
                fields.put(parts[i].substring(0, equals), decode(parts[i].substring(equals + 1)));
            }
            events.add(new BridgeEvent(parts[2], fields));
        }
        return new PollBatch(nextCursor, events);
    }

    private void applyBridgeEvent(BridgeEvent event) {
        if (event.type().equals("verify")) applyVerification(event.fields());
        if (event.type().equals("chat")) applyDiscordChat(event.fields());
    }

    private void applyVerification(Map<String, String> fields) {
        UUID uuid;
        try { uuid = UUID.fromString(fields.getOrDefault("uuid", "")); } catch (IllegalArgumentException exception) { return; }
        store.data().set("links." + uuid + ".verified", true);
        store.data().set("links." + uuid + ".discordUserId", fields.getOrDefault("discordUserId", ""));
        store.save();
        Player player = Bukkit.getPlayer(uuid);
        if (player != null) Text.send(player, "<green>✅ Your Minecraft account is verified. Welcome to BreadSMP.", Map.of());
    }

    private void applyDiscordChat(Map<String, String> fields) {
        String author = fields.getOrDefault("author", "Discord").replaceAll("[\\r\\n\\p{Cntrl}]", " ").replace("<", "").replace(">", "");
        String message = fields.getOrDefault("message", "").replaceAll("[\\r\\n\\p{Cntrl}]", " ").replace("<", "‹").replace(">", "›");
        message = message.codePoints().limit(256).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        if (!message.isBlank()) Bukkit.broadcast(Text.component("<dark_gray>[<aqua>Discord</aqua>] <white>" + author + "<gray>: <white>" + message, Map.of()));
    }

    private void sendHeartbeat() {
        if (!configured()) return;
        List<String> players = Bukkit.getOnlinePlayers().stream().map(Player::getName).sorted().toList();
        StringBuilder json = new StringBuilder("{\"online\":true,\"version\":\"").append(json(getServer().getMinecraftVersion())).append("\",\"players\":[");
        for (int i = 0; i < players.size(); i++) { if (i > 0) json.append(','); json.append('"').append(json(players.get(i))).append('"'); }
        json.append("]}");
        postJson("/bridge/heartbeat", json.toString());
    }

    private CompletableFuture<Boolean> postJson(String endpoint, String body) {
        if (!configured()) return CompletableFuture.completedFuture(false);
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(baseUrl() + endpoint))
                    .timeout(Duration.ofSeconds(10))
                    .header("content-type", "application/json; charset=utf-8")
                    .header("x-bread-signature", sign(body))
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
        } catch (RuntimeException exception) {
            bridgeWarning("request-prepare", "Bridge request could not be prepared: " + exception.getMessage());
            return CompletableFuture.completedFuture(false);
        }
        return http.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                .handle((response, error) -> {
                    if (error != null) {
                        bridgeWarning("request-" + endpoint, "Bridge request " + endpoint + " failed: " + error.getMessage());
                        return false;
                    }
                    if (response.statusCode() < 200 || response.statusCode() >= 300) {
                        bridgeWarning("request-http-" + endpoint, "Bridge request " + endpoint + " returned HTTP " + response.statusCode());
                        return false;
                    }
                    return true;
                });
    }

    private boolean configured() {
        String secret = getConfig().getString("bridge.secret", "");
        try {
            URI uri = URI.create(baseUrl());
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && secret.getBytes(StandardCharsets.UTF_8).length >= 32;
        } catch (RuntimeException exception) {
            return false;
        }
    }
    private void bridgeWarning(String key, String message) {
        long now = System.currentTimeMillis();
        Long previous = warningTimes.putIfAbsent(key, now);
        if (previous == null || now - previous >= 60_000L) {
            warningTimes.put(key, now);
            getLogger().warning(message);
        }
    }
    private String baseUrl() { return getConfig().getString("bridge.base-url", "").replaceAll("/$", ""); }
    private String sign(String value) { try { Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(getConfig().getString("bridge.secret", "").getBytes(StandardCharsets.UTF_8), "HmacSHA256")); return "sha256=" + HexFormatHolder.hex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8))); } catch (Exception exception) { throw new IllegalStateException("Could not sign bridge request", exception); } }
    private String createCode() { String alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; StringBuilder code = new StringBuilder(); for (int i = 0; i < 8; i++) code.append(alphabet.charAt(random.nextInt(alphabet.length()))); return code.toString(); }
    private String decode(String value) { try { return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8); } catch (IllegalArgumentException exception) { return ""; } }
    private String json(Object value) {
        StringBuilder output = new StringBuilder();
        for (char character : String.valueOf(value).toCharArray()) {
            switch (character) {
                case '"' -> output.append("\\\"");
                case '\\' -> output.append("\\\\");
                case '\b' -> output.append("\\b");
                case '\f' -> output.append("\\f");
                case '\n' -> output.append("\\n");
                case '\r' -> output.append("\\r");
                case '\t' -> output.append("\\t");
                default -> {
                    if (character < 0x20) output.append(String.format("\\u%04x", (int) character));
                    else output.append(character);
                }
            }
        }
        return output.toString();
    }
    private String formatSeconds(long seconds) { return seconds >= 60 ? (seconds / 60) + "m" : Math.max(1, seconds) + "s"; }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("breadsmp.bridge.admin")) { Text.send(sender, "<red>You do not have permission.", Map.of()); return true; }
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) { reloadConfig(); Text.send(sender, "<green>BreadSMP bridge configuration reloaded.", Map.of()); return true; }
        int linkedPlayers = store.data().getConfigurationSection("links") == null ? 0 : store.data().getConfigurationSection("links").getKeys(false).size();
        Text.send(sender, "<gray>BreadSMP bridge: <white>" + (configured() ? "configured" : "not configured") + "<gray>, linked players: <white>" + linkedPlayers, Map.of());
        return true;
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) { return List.of("reload", "status"); }

    private record BridgeEvent(String type, Map<String, String> fields) { }
    private record PollBatch(long nextCursor, List<BridgeEvent> events) { }

    private static final class HexFormatHolder {
        private static String hex(byte[] bytes) { StringBuilder output = new StringBuilder(bytes.length * 2); for (byte value : bytes) output.append(String.format("%02x", value)); return output.toString(); }
    }
}
