package com.breadsmp.valerefunds;

import com.breadsmp.common.Text;
import com.breadsmp.common.YamlStore;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Standalone death-refund case system for Paper. The plugin owns all case and
 * item state; the optional signed bridge only transports Discord notifications
 * and staff actions.
 */
public final class ValeRefundsPlugin extends JavaPlugin implements Listener, TabExecutor {
    private static final DateTimeFormatter CASE_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final AtomicBoolean polling = new AtomicBoolean(false);
    private final Map<String, Long> warningTimes = new ConcurrentHashMap<>();

    private YamlStore store;
    private BukkitTask retryTask;
    private volatile long cursor;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        store = new YamlStore(this, "data.yml");
        cursor = store.data().getLong("bridge.cursor", 0L);
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("refund") != null) {
            getCommand("refund").setExecutor(this);
            getCommand("refund").setTabCompleter(this);
        }

        long pollTicks = Math.max(20L, getConfig().getLong("bridge.poll-ticks", 40L));
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, this::pollEvents, pollTicks, pollTicks);
        long retryTicks = Math.max(200L, getConfig().getLong("bridge.retry-ticks", 1200L));
        retryTask = Bukkit.getScheduler().runTaskTimer(this, this::retryPendingCases, 100L, retryTicks);

        if (!configured()) {
            getLogger().warning("Discord refund buttons are disabled. Configure bridge.base-url, bridge.secret, and bridge.guild-id.");
        }
        getLogger().info("ValeRefunds enabled.");
    }

    @Override
    public void onDisable() {
        if (retryTask != null) retryTask.cancel();
        if (store != null) {
            store.data().set("bridge.cursor", cursor);
            store.save();
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (event.getKeepInventory()) return;
        if (getConfig().getStringList("ignore-worlds").contains(player.getWorld().getName())) return;

        List<ItemStack> items = snapshot(player);
        String cause = player.getLastDamageCause() == null || player.getLastDamageCause().getCause() == null
                ? "UNKNOWN" : player.getLastDamageCause().getCause().name();
        String location = formatLocation(player.getLocation());
        String caseId = createCase(player, cause, location, items);

        Text.send(player, "<gold>Your death was logged as refund case <yellow>" + caseId + "<gold>. Staff can review it.", Map.of());
        sendCaseToDiscord(caseId);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (mailbox(event.getPlayer().getUniqueId()).isEmpty()) return;
        Text.send(event.getPlayer(), "<gold>You have refund items waiting. Make room and run <yellow>/refund claim<gold>.", Map.of());
    }

    private List<ItemStack> snapshot(Player player) {
        List<ItemStack> items = new ArrayList<>();
        for (ItemStack item : player.getInventory().getStorageContents()) addIfPresent(items, item);
        for (ItemStack item : player.getInventory().getArmorContents()) addIfPresent(items, item);
        addIfPresent(items, player.getInventory().getItemInOffHand());
        return items;
    }

    private void addIfPresent(List<ItemStack> items, ItemStack item) {
        if (item != null && !item.getType().isAir() && item.getAmount() > 0) items.add(item.clone());
    }

    private String createCase(Player player, String cause, String location, List<ItemStack> items) {
        long sequence = store.data().getLong("sequence", 0L) + 1L;
        store.data().set("sequence", sequence);
        String caseId = "VR-" + LocalDate.now().format(CASE_DATE) + "-" + sequence;
        String root = casePath(caseId);

        store.data().set(root + ".player-name", player.getName());
        store.data().set(root + ".player-uuid", player.getUniqueId().toString());
        store.data().set(root + ".status", "Pending");
        store.data().set(root + ".created", System.currentTimeMillis());
        store.data().set(root + ".cause", clean(cause, 80));
        store.data().set(root + ".location", clean(location, 160));
        store.data().set(root + ".items", new ArrayList<>(items));
        store.data().set(root + ".discord-notified", false);

        List<String> playerCases = stringList("players." + player.getUniqueId() + ".cases");
        playerCases.add(caseId);
        store.data().set("players." + player.getUniqueId() + ".cases", playerCases);
        store.save();
        return caseId;
    }

    private void retryPendingCases() {
        if (!configured()) return;
        for (String caseId : allCaseIds()) {
            String root = casePath(caseId);
            if (!"Pending".equals(status(caseId)) || store.data().getBoolean(root + ".discord-notified", false)) continue;
            sendCaseToDiscord(caseId);
        }
    }

    private void sendCaseToDiscord(String caseId) {
        if (!configured() || !caseExists(caseId)) return;
        String body = casePayload(caseId);
        postJson("/bridge/refund-case", body).thenAccept(ok -> Bukkit.getScheduler().runTask(this, () -> {
            if (!caseExists(caseId)) return;
            if (ok) {
                store.data().set(casePath(caseId) + ".discord-notified", true);
                store.save();
            }
        }));
    }

    private String casePayload(String caseId) {
        String root = casePath(caseId);
        List<String> items = itemSummaries(caseId);
        StringBuilder body = new StringBuilder("{")
                .append("\"guildId\":\"").append(json(getConfig().getString("bridge.guild-id", ""))).append("\",")
                .append("\"caseId\":\"").append(json(caseId)).append("\",")
                .append("\"playerName\":\"").append(json(store.data().getString(root + ".player-name", "Unknown"))).append("\",")
                .append("\"playerUuid\":\"").append(json(store.data().getString(root + ".player-uuid", ""))).append("\",")
                .append("\"status\":\"").append(json(status(caseId))).append("\",")
                .append("\"cause\":\"").append(json(store.data().getString(root + ".cause", "UNKNOWN"))).append("\",")
                .append("\"location\":\"").append(json(store.data().getString(root + ".location", "Unknown"))).append("\",")
                .append("\"createdAt\":").append(store.data().getLong(root + ".created", System.currentTimeMillis())).append(",")
                .append("\"items\":[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) body.append(',');
            body.append('"').append(json(items.get(i))).append('"');
        }
        return body.append("]}").toString();
    }

    private void pollEvents() {
        if (!configured() || !polling.compareAndSet(false, true)) return;
        String path = "/bridge/events?cursor=" + cursor;
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                    .timeout(Duration.ofSeconds(10))
                    .header("x-bread-signature", sign(path))
                    .GET()
                    .build();
        } catch (RuntimeException exception) {
            polling.set(false);
            bridgeWarning("poll-prepare", "Could not prepare Discord refund poll: " + exception.getMessage());
            return;
        }
        http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).whenComplete((response, error) -> {
            if (error != null) {
                polling.set(false);
                bridgeWarning("poll", "Discord refund poll failed: " + error.getMessage());
                return;
            }
            if (response.statusCode() != 200) {
                polling.set(false);
                bridgeWarning("poll-http", "Discord refund poll returned HTTP " + response.statusCode());
                return;
            }
            PollBatch batch;
            try {
                batch = parseEventFeed(response.body());
            } catch (RuntimeException exception) {
                polling.set(false);
                bridgeWarning("poll-parse", "Discord refund poll returned malformed data: " + exception.getMessage());
                return;
            }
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
        if (!event.type().equals("refund_action")) return;
        if (!getConfig().getString("bridge.guild-id", "").equals(event.fields().getOrDefault("guildId", ""))) return;
        String caseId = event.fields().getOrDefault("caseId", "");
        if (!caseExists(caseId)) return;
        if (!"Pending".equals(status(caseId))) {
            postResult(caseId, status(caseId), "This case was already processed on the Minecraft server.", approvedBy(caseId), store.data().getString(casePath(caseId) + ".deny-reason", ""));
            return;
        }

        String action = event.fields().getOrDefault("action", "").toLowerCase(Locale.ROOT);
        String actor = event.fields().getOrDefault("actorTag", event.fields().getOrDefault("actorId", "Discord staff"));
        if (action.equals("approve")) {
            approveCase(caseId, actor);
        } else if (action.equals("deny")) {
            denyCase(caseId, actor, event.fields().getOrDefault("reason", "No reason supplied"));
        }
    }

    private void approveCase(String caseId, String actor) {
        if (!caseExists(caseId) || !"Pending".equals(status(caseId))) return;
        String root = casePath(caseId);
        store.data().set(root + ".approved-by", clean(actor, 120));
        store.data().set(root + ".approved-at", System.currentTimeMillis());
        store.data().set(root + ".status", "Approved");
        store.save();
        deliverCase(caseId);
    }

    private void denyCase(String caseId, String actor, String reason) {
        if (!caseExists(caseId) || !"Pending".equals(status(caseId))) return;
        String root = casePath(caseId);
        String safeReason = clean(reason, 300);
        store.data().set(root + ".status", "Denied");
        store.data().set(root + ".denied-by", clean(actor, 120));
        store.data().set(root + ".denied-at", System.currentTimeMillis());
        store.data().set(root + ".deny-reason", safeReason);
        store.save();

        Player target = target(caseId);
        if (target != null) Text.send(target, "<red>Refund case <yellow>" + caseId + "<red> was denied. Reason: <white>" + safeReason, Map.of());
        postResult(caseId, "Denied", "Refund denied: " + safeReason, actor, safeReason);
    }

    private void deliverCase(String caseId) {
        String uuidText = store.data().getString(casePath(caseId) + ".player-uuid", "");
        UUID uuid;
        try { uuid = UUID.fromString(uuidText); } catch (IllegalArgumentException exception) { return; }
        Player target = Bukkit.getPlayer(uuid);
        List<ItemStack> items = storedItems(caseId);
        if (target == null || !target.isOnline()) {
            appendMailbox(uuid, items);
            store.data().set(casePath(caseId) + ".status", "Approved - awaiting claim");
            store.data().set(casePath(caseId) + ".completed", System.currentTimeMillis());
            store.save();
            postResult(caseId, "Approved - awaiting claim", "Player is offline. Items are waiting in the refund mailbox.", approvedBy(caseId), "");
            return;
        }

        List<ItemStack> overflow = new ArrayList<>();
        for (ItemStack item : items) {
            Map<Integer, ItemStack> leftovers = target.getInventory().addItem(item.clone());
            overflow.addAll(leftovers.values().stream().map(ItemStack::clone).toList());
        }
        appendMailbox(uuid, overflow);
        String root = casePath(caseId);
        store.data().set(root + ".status", "Completed");
        store.data().set(root + ".completed", System.currentTimeMillis());
        store.data().set(root + ".delivered-to", target.getName());
        store.save();
        Text.send(target, "<green>Refund <yellow>" + caseId + "<green> has been delivered. Use <yellow>/refund claim<green> for overflow items.", Map.of());
        postResult(caseId, "Completed", "Refund delivered to the online inventory; overflow was placed in the refund mailbox.", approvedBy(caseId), "");
    }

    private void postResult(String caseId, String status, String message, String actor, String reason) {
        if (!configured()) return;
        String body = "{\"guildId\":\"" + json(getConfig().getString("bridge.guild-id", ""))
                + "\",\"caseId\":\"" + json(caseId)
                + "\",\"status\":\"" + json(status)
                + "\",\"message\":\"" + json(message)
                + "\",\"actor\":\"" + json(actor)
                + "\",\"reason\":\"" + json(reason) + "\"}";
        postJson("/bridge/refund-result", body);
    }

    private int claimMailbox(Player player) {
        List<ItemStack> remaining = new ArrayList<>();
        int claimed = 0;
        for (ItemStack item : mailbox(player.getUniqueId())) {
            Map<Integer, ItemStack> leftovers = player.getInventory().addItem(item.clone());
            if (leftovers.isEmpty()) claimed++;
            else remaining.addAll(leftovers.values().stream().map(ItemStack::clone).toList());
        }
        setMailbox(player.getUniqueId(), remaining);
        return claimed;
    }

    private List<ItemStack> mailbox(UUID uuid) {
        return itemList("mailbox." + uuid);
    }

    private void setMailbox(UUID uuid, List<ItemStack> items) {
        if (items.isEmpty()) store.data().set("mailbox." + uuid, null);
        else store.data().set("mailbox." + uuid, new ArrayList<>(items));
        store.save();
    }

    private void appendMailbox(UUID uuid, List<ItemStack> items) {
        if (items.isEmpty()) return;
        List<ItemStack> combined = mailbox(uuid);
        combined.addAll(items.stream().map(ItemStack::clone).toList());
        setMailbox(uuid, combined);
    }

    private Player target(String caseId) {
        try { return Bukkit.getPlayer(UUID.fromString(store.data().getString(casePath(caseId) + ".player-uuid", ""))); }
        catch (IllegalArgumentException exception) { return null; }
    }

    private String approvedBy(String caseId) { return store.data().getString(casePath(caseId) + ".approved-by", "Staff"); }

    private boolean caseExists(String caseId) { return store.data().getString(casePath(caseId) + ".player-uuid") != null; }

    private String status(String caseId) { return store.data().getString(casePath(caseId) + ".status", "Unknown"); }

    private List<String> allCaseIds() {
        ConfigurationSection section = store.data().getConfigurationSection("cases");
        return section == null ? List.of() : new ArrayList<>(section.getKeys(false));
    }

    private List<ItemStack> storedItems(String caseId) { return itemList(casePath(caseId) + ".items"); }

    private List<ItemStack> itemList(String path) {
        List<ItemStack> items = new ArrayList<>();
        for (Object value : store.data().getList(path, List.of())) if (value instanceof ItemStack item) items.add(item.clone());
        return items;
    }

    private List<String> stringList(String path) { return new ArrayList<>(store.data().getStringList(path)); }

    private List<String> itemSummaries(String caseId) {
        List<String> result = new ArrayList<>();
        for (ItemStack item : storedItems(caseId)) {
            result.add(item.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ') + " x" + item.getAmount());
        }
        return result;
    }

    private String caseItemsText(String caseId) {
        List<String> items = itemSummaries(caseId);
        if (items.isEmpty()) return "No items were found in the inventory snapshot.";
        return String.join(", ", items);
    }

    private String casePath(String caseId) { return "cases." + caseId; }

    private String formatLocation(Location location) {
        return location.getWorld().getName() + " " + location.getBlockX() + ", " + location.getBlockY() + ", " + location.getBlockZ();
    }

    private void showCase(CommandSender sender, String caseId) {
        String root = casePath(caseId);
        Text.send(sender, "<gold>Case <yellow>" + caseId, Map.of());
        Text.send(sender, "<gray>Player: <white>" + clean(store.data().getString(root + ".player-name", "Unknown"), 40), Map.of());
        Text.send(sender, "<gray>Status: <white>" + status(caseId), Map.of());
        Text.send(sender, "<gray>Cause: <white>" + clean(store.data().getString(root + ".cause", "UNKNOWN"), 80), Map.of());
        Text.send(sender, "<gray>Location: <white>" + clean(store.data().getString(root + ".location", "Unknown"), 160), Map.of());
        Text.send(sender, "<gray>Items: <white>" + clean(caseItemsText(caseId), 800), Map.of());
    }

    private boolean staff(CommandSender sender) {
        if (sender.hasPermission("vale.refund.staff")) return true;
        Text.send(sender, "<red>You do not have permission to use staff refund commands.", Map.of());
        return false;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String action = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        if (action.equals("claim")) {
            if (!(sender instanceof Player player)) { Text.send(sender, "<red>Only a player can claim a refund.", Map.of()); return true; }
            int claimed = claimMailbox(player);
            Text.send(player, claimed == 0 ? "<yellow>Your inventory is full or you have no refund items waiting." : "<green>Claimed <yellow>" + claimed + "<green> refund item stack(s).", Map.of());
            return true;
        }
        if (action.equals("status")) {
            if (!(sender instanceof Player player)) { Text.send(sender, "<red>Only a player can view personal refund status.", Map.of()); return true; }
            List<String> cases = stringList("players." + player.getUniqueId() + ".cases");
            Text.send(player, "<gold>Your refund cases:", Map.of());
            if (cases.isEmpty()) Text.send(player, "<gray>You have no recorded refund cases.", Map.of());
            for (String caseId : cases) Text.send(player, "<yellow>" + caseId + " <gray>- " + status(caseId), Map.of());
            return true;
        }
        if (!staff(sender)) return true;
        if (action.equals("help")) {
            Text.send(sender, "<gold>/refund list <gray>• list pending cases", Map.of());
            Text.send(sender, "<gold>/refund view <case> <gray>• inspect a case", Map.of());
            Text.send(sender, "<gold>/refund approve <case> <gray>• approve and deliver", Map.of());
            Text.send(sender, "<gold>/refund deny <case> <reason> <gray>• deny a case", Map.of());
            return true;
        }
        if (action.equals("list")) {
            Text.send(sender, "<gold>Pending refund cases:", Map.of());
            int found = 0;
            for (String caseId : allCaseIds()) if (status(caseId).equals("Pending")) {
                Text.send(sender, "<yellow>" + caseId + " <gray>- " + clean(store.data().getString(casePath(caseId) + ".player-name", "Unknown"), 40) + " (" + clean(store.data().getString(casePath(caseId) + ".cause", "UNKNOWN"), 80) + ")", Map.of());
                found++;
            }
            if (found == 0) Text.send(sender, "<gray>There are no pending cases.", Map.of());
            return true;
        }
        if (args.length < 2) { Text.send(sender, "<red>Usage: /refund " + action + " <case> [reason]", Map.of()); return true; }
        String caseId = args[1];
        if (!caseExists(caseId)) { Text.send(sender, "<red>That refund case does not exist.", Map.of()); return true; }
        if (action.equals("view")) { showCase(sender, caseId); return true; }
        if (action.equals("approve")) {
            if (!status(caseId).equals("Pending")) { Text.send(sender, "<red>That case is already " + status(caseId) + ".", Map.of()); return true; }
            approveCase(caseId, "Minecraft:" + sender.getName());
            Text.send(sender, "<green>Approved case <yellow>" + caseId + "<green>.", Map.of());
            return true;
        }
        if (action.equals("deny")) {
            if (!status(caseId).equals("Pending")) { Text.send(sender, "<red>That case is already " + status(caseId) + ".", Map.of()); return true; }
            String reason = args.length > 2 ? String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)) : "No reason supplied";
            denyCase(caseId, "Minecraft:" + sender.getName(), reason);
            Text.send(sender, "<green>Denied case <yellow>" + caseId + "<green>.", Map.of());
            return true;
        }
        Text.send(sender, "<red>Unknown refund action. Use /refund for help.", Map.of());
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return List.of("status", "claim", "list", "view", "approve", "deny");
        if (args.length == 2 && !args[0].equalsIgnoreCase("status") && !args[0].equalsIgnoreCase("claim")) return allCaseIds();
        return List.of();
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
            bridgeWarning("request-prepare", "Could not prepare Discord refund request: " + exception.getMessage());
            return CompletableFuture.completedFuture(false);
        }
        return http.sendAsync(request, HttpResponse.BodyHandlers.discarding()).handle((response, error) -> {
            if (error != null) {
                bridgeWarning("request-" + endpoint, "Discord refund request failed: " + error.getMessage());
                return false;
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                bridgeWarning("request-http-" + endpoint, "Discord refund request returned HTTP " + response.statusCode());
                return false;
            }
            return true;
        });
    }

    private boolean configured() {
        String guildId = getConfig().getString("bridge.guild-id", "");
        String secret = getConfig().getString("bridge.secret", "");
        try {
            URI uri = URI.create(baseUrl());
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && guildId.matches("\\d{15,25}")
                    && secret.getBytes(StandardCharsets.UTF_8).length >= 32;
        } catch (RuntimeException exception) { return false; }
    }

    private String baseUrl() { return getConfig().getString("bridge.base-url", "").replaceAll("/$", ""); }

    private String sign(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(getConfig().getString("bridge.secret", "").getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            StringBuilder output = new StringBuilder("sha256=");
            for (byte b : mac.doFinal(value.getBytes(StandardCharsets.UTF_8))) output.append(String.format("%02x", b));
            return output.toString();
        } catch (Exception exception) { throw new IllegalStateException("Could not sign bridge request", exception); }
    }

    private String decode(String value) {
        try { return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8); }
        catch (IllegalArgumentException exception) { return ""; }
    }

    private void bridgeWarning(String key, String message) {
        long now = System.currentTimeMillis();
        Long previous = warningTimes.putIfAbsent(key, now);
        if (previous == null || now - previous >= 60_000L) {
            warningTimes.put(key, now);
            getLogger().warning(message);
        }
    }

    private String clean(String value, int max) {
        String text = String.valueOf(value == null ? "" : value).replaceAll("[\\r\\n\\p{Cntrl}]", " ").replace("<", "‹").replace(">", "›").trim();
        return text.length() <= max ? text : text.substring(0, Math.max(0, max - 1)) + "…";
    }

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
                default -> { if (character < 0x20) output.append(String.format("\\u%04x", (int) character)); else output.append(character); }
            }
        }
        return output.toString();
    }

    private record BridgeEvent(String type, Map<String, String> fields) { }
    private record PollBatch(long nextCursor, List<BridgeEvent> events) { }
}
