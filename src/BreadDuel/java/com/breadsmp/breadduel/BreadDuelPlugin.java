package com.breadsmp.breadduel;

import com.breadsmp.common.Cooldowns;
import com.breadsmp.common.CustomContent;
import com.breadsmp.common.PremiumGate;
import com.breadsmp.common.Text;
import com.breadsmp.common.Webhooks;
import com.breadsmp.common.YamlStore;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.GameMode;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class BreadDuelPlugin extends JavaPlugin implements Listener, TabExecutor {
    private YamlStore store;
    private final Map<UUID, Request> requests = new HashMap<>();
    private final Map<UUID, Match> active = new HashMap<>();
    private final Map<UUID, Snapshot> pendingRestores = new HashMap<>();
    private final Map<UUID, Snapshot> spectators = new HashMap<>();
    private final Cooldowns cooldowns = new Cooldowns();

    @Override public void onEnable() {
        saveDefaultConfig(); store = new YamlStore(this, "data.yml"); getServer().getPluginManager().registerEvents(this, this);
        registerRecipes();
        if (getCommand("duel") != null) getCommand("duel").setExecutor(this);
    }
    @Override public void onDisable() { for (Match match : new ArrayList<>(new java.util.HashSet<>(active.values()))) finish(match, null); if (store != null) store.save(); }

    @EventHandler public void onQuit(PlayerQuitEvent event) { Player player = event.getPlayer(); Match match = active.get(player.getUniqueId()); if (match != null) finish(match, other(match, player)); spectators.remove(player.getUniqueId()); requests.entrySet().removeIf(entry -> entry.getKey().equals(player.getUniqueId()) || entry.getValue().player().equals(player.getUniqueId())); }
    @EventHandler public void onRespawn(org.bukkit.event.player.PlayerRespawnEvent event) { Snapshot snapshot = pendingRestores.remove(event.getPlayer().getUniqueId()); if (snapshot != null) Bukkit.getScheduler().runTask(this, () -> restore(snapshot)); }
    @EventHandler public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim) || !(event.getDamager() instanceof Player attacker)) return;
        Match vm = active.get(victim.getUniqueId()), am = active.get(attacker.getUniqueId());
        if (vm == null && am == null) return;
        if (vm == null || am == null || vm != am || !vm.started) event.setCancelled(true);
    }
    @EventHandler public void onCommandPreprocess(PlayerCommandPreprocessEvent event) { String message = event.getMessage().toLowerCase(java.util.Locale.ROOT); if (active.containsKey(event.getPlayer().getUniqueId()) && getConfig().getBoolean("match.prevent-commands", true) && !message.startsWith("/duel leave")) event.setCancelled(true); }
    @EventHandler public void onDeath(PlayerDeathEvent event) {
        Match match = active.get(event.getEntity().getUniqueId()); if (match == null) return;
        event.setKeepInventory(true); event.getDrops().clear(); event.setDroppedExp(0); Player winner = event.getEntity().getKiller(); if (winner == null || !active.containsKey(winner.getUniqueId()) || active.get(winner.getUniqueId()) != match) winner = other(match, event.getEntity()); finish(match, winner);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { sender.sendMessage("Player only."); return true; }
        if (args.length == 0) { Text.send(player, "<gray>/duel <player>, /duel accept <player>, /duel leave, /duel spectate <player>, /duel kits", Map.of()); return true; }
        switch (args[0].toLowerCase()) {
            case "accept" -> accept(player, args);
            case "deny" -> deny(player, args);
            case "leave" -> { Match match = active.get(player.getUniqueId()); if (match != null) finish(match, other(match, player)); else restoreSpectator(player); }
            case "spectate" -> spectate(player, args);
            case "kits" -> Text.send(player, "<gold>Available kits: <white>crystal, netherite, axe, sword, mace, uhc", Map.of());
            case "reload" -> { if (!player.hasPermission("breadsmp.duel.admin.reload")) { Text.send(player, "<red>You do not have permission.", Map.of()); break; } reloadConfig(); Text.send(player, "<green>Configuration reloaded.", Map.of()); }
            case "arena" -> { if (!player.hasPermission("breadsmp.duel.admin.arena")) { Text.send(player, "<red>You do not have permission.", Map.of()); break; } Text.send(player, "<gray>Arenas use the current location in this standalone build; premium servers can add named arenas through the config API.", Map.of()); }
            default -> request(player, args);
        }
        return true;
    }

    private void request(Player sender, String[] args) {
        Player target = Bukkit.getPlayerExact(args[0]); if (target == null || target.equals(sender)) { Text.send(sender, "<red>Player is not online or invalid.", Map.of()); return; }
        if (active.containsKey(sender.getUniqueId()) || active.containsKey(target.getUniqueId())) { Text.send(sender, "<red>One of you is already in a duel.", Map.of()); return; }
        if (!cooldowns.ready(sender.getUniqueId(), "request")) { Text.send(sender, "<yellow>Wait before sending another request.", Map.of()); return; }
        String kit = args.length > 1 ? args[1].toLowerCase() : getConfig().getString("kits.default", "sword");
        if (!allowedKits(sender).contains(kit)) { Text.send(sender, premium(sender) ? "<red>That kit is not configured." : "<yellow>Free mode only includes the default duel kit.", Map.of()); return; }
        requests.put(target.getUniqueId(), new Request(sender.getUniqueId(), kit, System.currentTimeMillis() + getConfig().getLong("requests.expiry-seconds", 60) * 1000L)); cooldowns.set(sender.getUniqueId(), "request", requestCooldown(sender));
        Text.send(sender, "<green>Duel request sent to " + target.getName() + " using " + kit + ".", Map.of()); Text.send(target, "<yellow>" + sender.getName() + " challenged you using " + kit + ". Use /duel accept " + sender.getName() + ".", Map.of());
    }
    private void accept(Player target, String[] args) {
        Request request = requests.get(target.getUniqueId()); UUID requester = request == null ? null : request.player(); Player named = args.length > 1 ? Bukkit.getPlayerExact(args[1]) : null;
        if (request == null || request.expiresAt() < System.currentTimeMillis() || (named != null && !named.getUniqueId().equals(requester))) { requests.remove(target.getUniqueId()); Text.send(target, "<red>No matching duel request.", Map.of()); return; }
        requests.remove(target.getUniqueId()); Player challenger = Bukkit.getPlayer(requester); if (challenger == null) return; if (active.containsKey(target.getUniqueId()) || active.containsKey(challenger.getUniqueId())) return; start(challenger, target, request.kit());
    }
    private void deny(Player target, String[] args) { requests.remove(target.getUniqueId()); Text.send(target, "<yellow>Duel request denied.", Map.of()); }
    private void start(Player a, Player b, String kit) {
        Match match = new Match(new Snapshot(a), new Snapshot(b), kit); active.put(a.getUniqueId(), match); active.put(b.getUniqueId(), match);
        prepareKit(a, kit); prepareKit(b, kit);
        Location center = a.getLocation().clone(); a.teleport(center); b.teleport(center.clone().add(3, 0, 0));
        Text.send(a, "<gold>Duel begins in 5 seconds.", Map.of()); Text.send(b, "<gold>Duel begins in 5 seconds.", Map.of());
        Bukkit.getScheduler().runTaskLater(this, () -> { if (!active.containsKey(a.getUniqueId()) || active.get(a.getUniqueId()) != match) return; match.started = true; Text.send(a, "<green>Fight!", Map.of()); Text.send(b, "<green>Fight!", Map.of()); }, getConfig().getLong("match.countdown-seconds", 5) * 20L);
    }
    private void spectate(Player spectator, String[] args) { if (args.length < 2) { Text.send(spectator, "<red>Usage: /duel spectate <player>", Map.of()); return; } Player target = Bukkit.getPlayerExact(args[1]); if (target == null || !active.containsKey(target.getUniqueId())) { Text.send(spectator, "<red>That player is not in a duel.", Map.of()); return; } spectators.putIfAbsent(spectator.getUniqueId(), new Snapshot(spectator)); spectator.setGameMode(GameMode.SPECTATOR); spectator.teleport(target.getLocation()); Text.send(spectator, "<gray>Now spectating. Use <white>/duel leave <gray>to return.", Map.of()); }
    private ItemStack duelToken() { return CustomContent.item(this, Material.ECHO_SHARD, "<light_purple>Duel Token", 9141); }
    private ItemStack arenaKey() { return CustomContent.item(this, Material.TRIPWIRE_HOOK, "<gold>Arena Key", 9142); }
    private void registerRecipes() { CustomContent.shaped(this, "duel_token", duelToken(), new String[]{"EGE", "GSG", "EGE"}, Map.of('E', Material.EMERALD, 'G', Material.GOLD_INGOT, 'S', Material.NETHER_STAR)); CustomContent.shaped(this, "arena_key", arenaKey(), new String[]{"IRI", "RDR", "IRI"}, Map.of('I', Material.IRON_INGOT, 'R', Material.REDSTONE, 'D', Material.DIAMOND)); }
    private void finish(Match match, Player winner) {
        if (match.finished) return; match.finished = true; active.remove(match.a.uuid()); active.remove(match.b.uuid());
        Player loser = winner == null ? null : (winner.getUniqueId().equals(match.a.uuid()) ? match.b.player() : match.a.player());
        if (winner != null && loser != null) Text.broadcast(this, Text.message(this, "broadcasts.result", "<yellow>{winner} defeated {loser} in a duel."), Map.of("winner", winner.getName(), "loser", loser.getName(), "kit", match.kit), PremiumGate.serverHasPremium("BreadDuel"));
        if (winner != null && loser != null && PremiumGate.serverHasPremium("BreadDuel")) Webhooks.send(this, getConfig().getString("integrations.discord-webhook", ""), winner.getName() + " defeated " + loser.getName() + " in a " + match.kit + " duel");
        pendingRestores.put(match.a.uuid(), match.a); pendingRestores.put(match.b.uuid(), match.b);
        restore(match.a); restore(match.b);
        Bukkit.getScheduler().runTask(this, () -> { restore(match.a); restore(match.b); });
    }
    private Player other(Match match, Player player) { return player.getUniqueId().equals(match.a.uuid()) ? match.b.player() : match.a.player(); }
    private void restore(Snapshot snapshot) { Player player = snapshot.player(); if (player == null || !player.isOnline() || player.isDead()) return; pendingRestores.remove(snapshot.uuid()); player.getInventory().setContents(cloneItems(snapshot.contents)); player.getInventory().setArmorContents(cloneItems(snapshot.armor)); for (PotionEffect effect : player.getActivePotionEffects()) player.removePotionEffect(effect.getType()); for (PotionEffect effect : snapshot.effects) player.addPotionEffect(effect); player.setFoodLevel(snapshot.food); player.setSaturation(snapshot.saturation); player.setFireTicks(snapshot.fireTicks); player.setFallDistance(snapshot.fallDistance); player.setGameMode(snapshot.gameMode); player.setAllowFlight(snapshot.allowFlight); player.setFlying(snapshot.flying && snapshot.allowFlight); player.teleport(snapshot.location); player.setHealth(Math.min(player.getMaxHealth(), Math.max(1.0, snapshot.health))); }
    private void restoreSpectator(Player player) { Snapshot snapshot = spectators.remove(player.getUniqueId()); if (snapshot == null) { Text.send(player, "<gray>You are not spectating a duel.", Map.of()); return; } restore(snapshot); }
    private void prepareKit(Player player, String kit) { player.getInventory().clear(); player.setGameMode(GameMode.SURVIVAL); player.setFireTicks(0); player.setFallDistance(0); player.setAllowFlight(false); player.setFlying(false); player.getInventory().setArmorContents(new ItemStack[]{new ItemStack(Material.NETHERITE_BOOTS), new ItemStack(Material.NETHERITE_LEGGINGS), new ItemStack(Material.NETHERITE_CHESTPLATE), new ItemStack(Material.NETHERITE_HELMET)}); switch (kit) { case "crystal" -> { player.getInventory().addItem(new ItemStack(Material.NETHERITE_SWORD), new ItemStack(Material.OBSIDIAN, 64), new ItemStack(Material.END_CRYSTAL, 64), new ItemStack(Material.GOLDEN_APPLE, 16), new ItemStack(Material.ENDER_PEARL, 16)); } case "axe", "mace" -> { player.getInventory().addItem(new ItemStack(Material.NETHERITE_AXE), new ItemStack(Material.SHIELD), new ItemStack(Material.GOLDEN_APPLE, 16), new ItemStack(Material.TOTEM_OF_UNDYING, 2)); } case "uhc" -> { player.getInventory().addItem(new ItemStack(Material.DIAMOND_SWORD), new ItemStack(Material.BOW), new ItemStack(Material.ARROW, 64), new ItemStack(Material.GOLDEN_APPLE, 8)); } default -> player.getInventory().addItem(new ItemStack(Material.NETHERITE_SWORD), new ItemStack(Material.SHIELD), new ItemStack(Material.GOLDEN_APPLE, 16), new ItemStack(Material.ENDER_PEARL, 8)); } }
    private ItemStack[] cloneItems(ItemStack[] items) { ItemStack[] copy = new ItemStack[items.length]; for (int i = 0; i < items.length; i++) copy[i] = items[i] == null ? null : items[i].clone(); return copy; }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) { return List.of("accept", "deny", "leave", "spectate", "kits", "arena", "reload"); }

    private boolean premium(Player player) { return PremiumGate.hasAccess(player, "BreadDuel"); }
    private List<String> allowedKits(Player player) { List<String> kits = premium(player) ? getConfig().getStringList("kits.enabled") : getConfig().getStringList("free.kits"); if (kits.isEmpty()) kits = List.of(getConfig().getString("kits.default", "sword")); return kits.stream().map(String::toLowerCase).distinct().toList(); }
    private long requestCooldown(Player player) { return (premium(player) ? getConfig().getLong("requests.send-cooldown-seconds", 10) : getConfig().getLong("free.request-cooldown-seconds", 20)) * 1000L; }
    private record Request(UUID player, String kit, long expiresAt) { }
    private final class Match { private final Snapshot a, b; private final String kit; private boolean started, finished; private Match(Snapshot a, Snapshot b, String kit) { this.a = a; this.b = b; this.kit = kit; } }
    private final class Snapshot { private final UUID id; private final ItemStack[] contents, armor; private final Location location; private final double health; private final int food; private final float saturation; private final int fireTicks; private final float fallDistance; private final GameMode gameMode; private final boolean allowFlight, flying; private final List<PotionEffect> effects;
        private Snapshot(Player player) { id = player.getUniqueId(); contents = cloneItems(player.getInventory().getContents()); armor = cloneItems(player.getInventory().getArmorContents()); location = player.getLocation().clone(); health = player.getHealth(); food = player.getFoodLevel(); saturation = player.getSaturation(); fireTicks = player.getFireTicks(); fallDistance = player.getFallDistance(); gameMode = player.getGameMode(); allowFlight = player.getAllowFlight(); flying = player.isFlying(); effects = new ArrayList<>(player.getActivePotionEffects()); }
        private UUID uuid() { return id; } private Player player() { return Bukkit.getPlayer(id); }
    }
}
