package com.breadsmp.breadranked;

import com.breadsmp.common.Cooldowns;
import com.breadsmp.common.CustomContent;
import com.breadsmp.common.PremiumGate;
import com.breadsmp.common.Text;
import com.breadsmp.common.Webhooks;
import com.breadsmp.common.YamlStore;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class BreadRankedPlugin extends JavaPlugin implements Listener, TabExecutor {
    private YamlStore store;
    private final Set<UUID> queue = new HashSet<>();
    private final Map<UUID, Long> recentLosses = new HashMap<>();
    private final Cooldowns cooldowns = new Cooldowns();

    @Override public void onEnable() {
        saveDefaultConfig(); store = new YamlStore(this, "data.yml"); registerRecipes();
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("rank") != null) getCommand("rank").setExecutor(this);
        if (getCommand("ranked") != null) getCommand("ranked").setExecutor(this);
        for (Player player : Bukkit.getOnlinePlayers()) ensure(player);
    }
    @Override public void onDisable() { if (store != null) store.save(); }
    @EventHandler public void onJoin(PlayerJoinEvent event) { ensure(event.getPlayer()); }
    @EventHandler public void onQuit(PlayerQuitEvent event) { queue.remove(event.getPlayer().getUniqueId()); store.save(); }

    @EventHandler public void onDeath(PlayerDeathEvent event) {
        Player winner = event.getEntity().getKiller();
        Player loser = event.getEntity();
        if (winner == null || winner.equals(loser) || winner.getWorld() != loser.getWorld()) return;
        if (winner.isInvulnerable() || loser.isInvulnerable()) return;
        long now = System.currentTimeMillis();
        if (now - recentLosses.getOrDefault(loser.getUniqueId(), 0L) < getConfig().getLong("rating.repeat-kill-protection-seconds", 30) * 1000L) return;
        if (!kit(winner).equals(kit(loser))) return;
        recentLosses.put(loser.getUniqueId(), now);
        ensure(winner); ensure(loser);
        int winnerElo = elo(winner), loserElo = elo(loser);
        double expectedWinner = 1.0 / (1.0 + Math.pow(10.0, (loserElo - winnerElo) / 400.0));
        int change = Math.max(1, (int) Math.round(getConfig().getDouble("rating.k-factor", 32) * (1.0 - expectedWinner)));
        int minimum = getConfig().getInt("rating.minimum-elo", 0);
        setElo(winner, Math.max(minimum, winnerElo + change)); setElo(loser, Math.max(minimum, loserElo - change));
        increment(winner, "wins"); increment(loser, "losses");
        String message = Text.message(this, "broadcasts.public-match-result", "<yellow>{winner} defeated {loser} <gray>(+{elo}/-{elo_loss})");
        Text.broadcast(this, message, Map.of("winner", winner.getName(), "loser", loser.getName(), "elo", change, "elo_loss", change), PremiumGate.serverHasPremium("BreadRanked"));
        if (PremiumGate.serverHasPremium("BreadRanked")) Webhooks.send(this, getConfig().getString("integrations.discord-webhook", ""), winner.getName() + " defeated " + loser.getName() + " in " + kit(winner) + " ranked combat");
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { sender.sendMessage("Player only."); return true; }
        if (command.getName().equalsIgnoreCase("rank")) {
            Player target = args.length > 0 ? Bukkit.getPlayerExact(args[0]) : player;
            if (target == null) { Text.send(player, "<red>Player is not online.", Map.of()); return true; }
            ensure(target); Text.send(player, "<aqua>" + target.getName() + " <gray>kit: <white>" + kit(target) + " <gray>rating: <white>" + elo(target) + " <gray>division: <white>" + division(elo(target)) + " <gray>record: <white>" + wins(target) + "-" + losses(target), Map.of());
            return true;
        }
        if (args.length == 0) { Text.send(player, "<gray>/ranked top, /ranked season, /ranked queue", Map.of()); return true; }
        switch (args[0].toLowerCase()) {
            case "top" -> top(player);
            case "season" -> Text.send(player, "<gold>Season <white>" + getConfig().getString("seasons.id", "season-1") + " <gray>ends <white>" + getConfig().getString("seasons.ends-at", "not configured"), Map.of());
            case "queue" -> toggleQueue(player);
            case "kit" -> selectKit(player, args);
            case "reload" -> { if (!player.hasPermission("breadsmp.ranked.admin")) { Text.send(player, "<red>You do not have permission.", Map.of()); break; } reloadConfig(); Text.send(player, "<green>Configuration reloaded.", Map.of()); }
            default -> Text.send(player, "<red>Unknown ranked subcommand.", Map.of());
        }
        return true;
    }

    private void toggleQueue(Player player) {
        long cooldown = cooldowns.remaining(player.getUniqueId(), "queue");
        if (cooldown > 0) { Text.send(player, "<yellow>Wait " + Math.max(1, cooldown / 1000) + "s.", Map.of()); return; }
        if (!queue.add(player.getUniqueId())) { Text.send(player, "<yellow>You left the ranked queue.", Map.of()); }
        else { Text.send(player, "<green>You joined the solo ranked queue.", Map.of()); pairQueue(); }
        String cooldownPath = premium(player) ? "premium.queue-cooldown-seconds" : "free.queue-cooldown-seconds";
        cooldowns.set(player.getUniqueId(), "queue", getConfig().getLong(cooldownPath, premium(player) ? 10 : 20) * 1000L);
    }

    private void pairQueue() {
        if (queue.size() < 2) return;
        Player a = null, b = null;
        for (UUID firstId : new ArrayList<>(queue)) {
            Player first = Bukkit.getPlayer(firstId); if (first == null) { queue.remove(firstId); continue; }
            for (UUID secondId : new ArrayList<>(queue)) {
                if (firstId.equals(secondId)) continue;
                Player second = Bukkit.getPlayer(secondId); if (second != null && kit(first).equals(kit(second))) { a = first; b = second; break; }
            }
            if (a != null) break;
        }
        if (a == null || b == null) return;
        queue.remove(a.getUniqueId()); queue.remove(b.getUniqueId());
        Text.broadcast(this, "<aqua>Ranked pairing found: <white>{a} <gray>vs <white>{b}.", Map.of("a", a.getName(), "b", b.getName()), PremiumGate.serverHasPremium("BreadRanked"));
    }

    private void top(Player player) {
        List<String> keys = new ArrayList<>();
        if (store.data().getConfigurationSection("players") != null) keys.addAll(store.data().getConfigurationSection("players").getKeys(false));
        String visibleKit = premium(player) ? null : getConfig().getString("kits.default", "sword");
        keys.sort(Comparator.comparingInt((String key) -> { String selected = visibleKit == null ? store.data().getString("players." + key + ".kit", "sword") : visibleKit; return store.data().getInt("players." + key + ".kits." + selected + ".elo", 1000); }).reversed());
        int limit = premium(player) ? getConfig().getInt("leaderboard.size-premium", 100) : getConfig().getInt("leaderboard.size-free", 5);
        for (int i = 0; i < Math.min(limit, keys.size()); i++) {
            String key = keys.get(i); String selectedKit = visibleKit == null ? store.data().getString("players." + key + ".kit", "sword") : visibleKit; player.sendMessage(Text.component("<gray>" + (i + 1) + ". <white>" + store.data().getString("players." + key + ".name", key) + " <dark_gray>[" + selectedKit + "] <aqua>" + store.data().getInt("players." + key + ".kits." + selectedKit + ".elo", 1000), Map.of()));
        }
    }

    private void ensure(Player player) {
        String path = "players." + player.getUniqueId();
        String selected = store.data().getString(path + ".kit", getConfig().getString("kits.default", "sword"));
        if (!allowedKits(player).contains(selected.toLowerCase())) store.data().set(path + ".kit", getConfig().getString("kits.default", "sword").toLowerCase());
        if (!store.data().contains(path + ".elo")) store.data().set(path + ".elo", getConfig().getInt("rating.starting-elo", 1000));
        for (String kit : availableKits()) {
            String kitPath = path + ".kits." + kit;
            if (!store.data().contains(kitPath + ".elo")) store.data().set(kitPath + ".elo", getConfig().getInt("rating.starting-elo", 1000));
            if (!store.data().contains(kitPath + ".wins")) store.data().set(kitPath + ".wins", 0);
            if (!store.data().contains(kitPath + ".losses")) store.data().set(kitPath + ".losses", 0);
        }
        store.data().set(path + ".name", player.getName()); store.data().set(path + ".season", getConfig().getString("seasons.id", "season-1"));
    }
    private String kit(Player player) { ensure(player); return store.data().getString("players." + player.getUniqueId() + ".kit", "sword"); }
    private int elo(Player player) { ensure(player); return store.data().getInt("players." + player.getUniqueId() + ".kits." + kit(player) + ".elo", 1000); }
    private void setElo(Player player, int value) { store.data().set("players." + player.getUniqueId() + ".kits." + kit(player) + ".elo", value); }
    private int wins(Player player) { return store.data().getInt("players." + player.getUniqueId() + ".kits." + kit(player) + ".wins", 0); }
    private int losses(Player player) { return store.data().getInt("players." + player.getUniqueId() + ".kits." + kit(player) + ".losses", 0); }
    private void increment(Player player, String field) { String path = "players." + player.getUniqueId() + ".kits." + kit(player) + "." + field; store.data().set(path, store.data().getInt(path, 0) + 1); }
    private void selectKit(Player player, String[] args) { if (args.length < 2) { Text.send(player, "<gray>Kit: <white>" + kit(player) + " <gray>(" + String.join(", ", allowedKits(player)) + ")", Map.of()); return; } String value = args[1].toLowerCase(); if (!allowedKits(player).contains(value)) { Text.send(player, premium(player) ? "<red>Unknown kit." : "<yellow>Free mode only includes the default kit. Upgrade to unlock the full kit roster.", Map.of()); return; } store.data().set("players." + player.getUniqueId() + ".kit", value); ensure(player); store.save(); Text.send(player, "<green>Ranked kit set to <white>" + value + ".", Map.of()); }
    private ItemStack rankedToken() { return CustomContent.item(this, Material.ECHO_SHARD, "<aqua>Ranked Token", 9111); }
    private ItemStack divisionBadge() { return CustomContent.item(this, Material.PAPER, "<gold>Division Badge", 9112); }
    private void registerRecipes() { CustomContent.shaped(this, "ranked_token", rankedToken(), new String[]{"EGE", "GSG", "EGE"}, Map.of('E', Material.EMERALD, 'G', Material.GOLD_INGOT, 'S', Material.DIAMOND)); CustomContent.shaped(this, "division_badge", divisionBadge(), new String[]{"GGG", "GPG", "GGG"}, Map.of('G', Material.GOLD_INGOT, 'P', Material.PAPER)); }
    private String division(int elo) { if (elo >= 1600) return "Diamond"; if (elo >= 1300) return "Platinum"; if (elo >= 1100) return "Gold"; if (elo >= 900) return "Silver"; return "Bronze"; }
    private List<String> availableKits() { List<String> kits = new ArrayList<>(getConfig().getStringList("kits.available")); if (kits.isEmpty()) kits.add(getConfig().getString("kits.default", "sword")); return kits.stream().map(String::toLowerCase).distinct().toList(); }
    private List<String> allowedKits(Player player) { if (premium(player)) return availableKits(); List<String> free = new ArrayList<>(getConfig().getStringList("free.kits")); if (free.isEmpty()) free.add(getConfig().getString("kits.default", "sword")); return free.stream().map(String::toLowerCase).filter(availableKits()::contains).distinct().toList(); }
    private boolean premium(Player player) { return PremiumGate.hasAccess(player, "BreadRanked"); }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) { return List.of("top", "season", "queue", "kit", "reload"); }
}
