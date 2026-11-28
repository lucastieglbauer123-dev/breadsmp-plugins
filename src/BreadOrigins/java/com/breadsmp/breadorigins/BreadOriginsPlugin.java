package com.breadsmp.breadorigins;

import com.breadsmp.common.Cooldowns;
import com.breadsmp.common.CustomContent;
import com.breadsmp.common.PremiumGate;
import com.breadsmp.common.Text;
import com.breadsmp.common.Webhooks;
import com.breadsmp.common.YamlStore;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class BreadOriginsPlugin extends JavaPlugin implements Listener, TabExecutor {
    private YamlStore store;
    private final Cooldowns cooldowns = new Cooldowns();
    private final java.util.Set<UUID> applied = new java.util.HashSet<>();
    private NamespacedKey appliedEffectsKey;

    @Override public void onEnable() {
        saveDefaultConfig(); store = new YamlStore(this, "data.yml"); appliedEffectsKey = new NamespacedKey(this, "applied-effects"); getServer().getPluginManager().registerEvents(this, this); registerRecipes();
        if (getCommand("origin") != null) getCommand("origin").setExecutor(this); if (getCommand("origins") != null) getCommand("origins").setExecutor(this);
        for (Player player : Bukkit.getOnlinePlayers()) apply(player);
    }
    @Override public void onDisable() { if (store != null) store.save(); }
    @EventHandler public void onJoin(PlayerJoinEvent event) { apply(event.getPlayer()); if (origin(event.getPlayer()) == null && getConfig().getBoolean("selection.require-choice-on-first-join", true)) Text.send(event.getPlayer(), "<yellow>Choose an origin with /origin menu.", Map.of()); }
    @EventHandler public void onWorld(PlayerChangedWorldEvent event) { apply(event.getPlayer()); }
    @EventHandler public void onRespawn(PlayerRespawnEvent event) { Bukkit.getScheduler().runTask(this, () -> apply(event.getPlayer())); }
    @EventHandler public void onQuit(PlayerQuitEvent event) { store.save(); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { sender.sendMessage("Player only."); return true; }
        if (command.getName().equalsIgnoreCase("origins")) { list(player); return true; }
        if (args.length == 0) { show(player); return true; }
        switch (args[0].toLowerCase()) {
            case "choose" -> { if (args.length > 1) choose(player, args[1]); else menu(player); }
            case "menu" -> menu(player);
            case "random" -> random(player);
            case "ability" -> ability(player);
            case "set" -> { if (args.length > 2 && player.hasPermission("breadsmp.origins.admin.set")) set(Bukkit.getPlayerExact(args[1]), args[2], player); }
            case "reset" -> { if (args.length > 1 && player.hasPermission("breadsmp.origins.admin.reset")) reset(Bukkit.getPlayerExact(args[1])); }
            case "reload" -> { if (!player.hasPermission("breadsmp.origins.admin.reload")) { Text.send(player, "<red>You do not have permission.", Map.of()); break; } reloadConfig(); Text.send(player, "<green>Configuration reloaded.", Map.of()); }
            default -> show(player);
        }
        return true;
    }

    private void show(Player player) { String origin = origin(player); if (origin == null) Text.send(player, "<yellow>No origin selected. Use /origin menu.", Map.of()); else Text.send(player, "<light_purple>Origin: <white>" + display(origin) + " <gray>— " + getConfig().getString("origins." + origin + ".description", "No description."), Map.of()); }
    private void menu(Player player) { List<String> origins = available(player); Text.send(player, "<dark_purple>Available origins:", Map.of()); for (String id : origins) Text.send(player, "<gray>- <white>" + display(id) + " <dark_gray>" + getConfig().getString("origins." + id + ".description", ""), Map.of()); Text.send(player, "<gray>Choose one with <white>/origin choose <origin>", Map.of()); }
    private void list(Player player) { Text.send(player, "<gray>Origins: <white>" + String.join(", ", available(player)), Map.of()); }
    private void random(Player player) { List<String> choices = available(player); if (choices.isEmpty()) return; Collections.shuffle(choices); choose(player, choices.get(0)); }
    private void choose(Player player, String id) {
        if (!available(player).contains(id.toLowerCase())) { Text.send(player, "<red>That origin is not available.", Map.of()); return; }
        if (origin(player) != null && !premium(player)) { long remaining = cooldowns.remaining(player.getUniqueId(), "selection"); if (remaining > 0) { Text.send(player, "<yellow>Wait " + Math.max(1, remaining / 1000) + "s before changing origin.", Map.of()); return; } cooldowns.set(player.getUniqueId(), "selection", getConfig().getLong("selection.change-cooldown-hours", 72) * 3600_000L * 2); }
        store.data().set("players." + player.getUniqueId() + ".origin", id.toLowerCase()); store.data().set("players." + player.getUniqueId() + ".name", player.getName()); store.save(); apply(player); Text.broadcast(this, Text.message(this, "broadcasts.selection", "<light_purple>{player} chose {origin}."), Map.of("player", player.getName(), "origin", display(id)), PremiumGate.serverHasPremium("BreadOrigins"));
        if (PremiumGate.serverHasPremium("BreadOrigins")) Webhooks.send(this, getConfig().getString("integrations.discord-webhook", ""), player.getName() + " chose origin " + id.toLowerCase());
    }
    private void ability(Player player) {
        String id = origin(player); if (id == null) { Text.send(player, "<yellow>Choose an origin first.", Map.of()); return; }
        if (!cooldowns.ready(player.getUniqueId(), "ability")) { Text.send(player, "<yellow>Wait before using your ability.", Map.of()); return; }
        long seconds = getConfig().getLong("origins." + id + ".ability.cooldown-seconds", id.equals("enderian") ? 35 : id.equals("titan") ? 45 : 25); cooldowns.set(player.getUniqueId(), "ability", seconds * 1000L * (premium(player) ? 1 : 2));
        switch (id) {
            case "avian" -> player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 40, 1, true, false));
            case "merling" -> player.addPotionEffect(new PotionEffect(PotionEffectType.WATER_BREATHING, 20 * 15, 0, true, false));
            case "titan" -> player.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, 20 * 8, 0, true, false));
            case "enderian" -> { Location target = player.getLocation().clone().add(player.getLocation().getDirection().normalize().multiply(8)); if (safeTeleport(target)) player.teleport(target); else Text.send(player, "<yellow>There is no safe landing spot in that direction.", Map.of()); }
            case "phantom" -> player.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, 20 * 8, 0, true, false));
            case "fox" -> player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 20 * 10, 1, true, false));
            default -> player.addPotionEffect(new PotionEffect(PotionEffectType.LUCK, 20 * 10, 0, true, false));
        }
        Text.send(player, "<green>Origin ability used.", Map.of());
    }
    private void set(Player target, String id, Player staff) { if (target == null || getConfig().getConfigurationSection("origins") == null || !getConfig().getConfigurationSection("origins").getKeys(false).contains(id.toLowerCase())) return; store.data().set("players." + target.getUniqueId() + ".origin", id.toLowerCase()); store.save(); apply(target); Text.send(staff, "<green>Origin updated.", Map.of()); }
    private void reset(Player target) { if (target == null) return; store.data().set("players." + target.getUniqueId() + ".origin", null); store.save(); apply(target); }
    private List<String> available(Player player) { List<String> all = new ArrayList<>(); if (getConfig().getConfigurationSection("origins") != null) all.addAll(getConfig().getConfigurationSection("origins").getKeys(false)); if (premium(player)) return all; List<String> configured = getConfig().getStringList("free.origins"); if (!configured.isEmpty()) return all.stream().filter(id -> configured.contains(id)).toList(); int limit = Math.min(getConfig().getInt("selection.free-origin-limit", 3), all.size()); return all.subList(0, limit); }
    private String origin(Player player) { return store.data().getString("players." + player.getUniqueId() + ".origin"); }
    private String display(String id) { return getConfig().getString("origins." + id + ".display-name", id); }
    private void apply(Player player) {
        String id = origin(player); clearOriginEffects(player); if (id == null) { applied.remove(player.getUniqueId()); return; }
        String passive = getConfig().getString("origins." + id + ".passive.type", "none"); switch (passive) { case "slow-fall" -> effect(player, PotionEffectType.SLOW_FALLING, 0); case "water-breathing" -> effect(player, PotionEffectType.WATER_BREATHING, 0); case "ender-sight" -> effect(player, PotionEffectType.NIGHT_VISION, 0); case "attribute" -> effect(player, PotionEffectType.HEALTH_BOOST, 1); case "speed" -> effect(player, PotionEffectType.SPEED, 0); case "fire-resistance" -> effect(player, PotionEffectType.FIRE_RESISTANCE, 0); case "dolphins-grace" -> effect(player, PotionEffectType.DOLPHINS_GRACE, 0); default -> {} }
        String negative = getConfig().getString("origins." + id + ".negative.type", "none"); switch (negative) { case "weakness" -> effect(player, PotionEffectType.WEAKNESS, 0); case "slowness" -> effect(player, PotionEffectType.SLOWNESS, 0); case "hunger" -> effect(player, PotionEffectType.HUNGER, 0); default -> {} }
        applied.add(player.getUniqueId());
    }
    private void effect(Player player, PotionEffectType type, int amplifier) { player.addPotionEffect(new PotionEffect(type, 20 * 3600, amplifier, true, false)); String current = player.getPersistentDataContainer().getOrDefault(appliedEffectsKey, PersistentDataType.STRING, ""); String value = current.isBlank() || current.contains(type.getName()) ? current : current + "," + type.getName(); player.getPersistentDataContainer().set(appliedEffectsKey, PersistentDataType.STRING, value); }
    private void clearOriginEffects(Player player) { String current = player.getPersistentDataContainer().get(appliedEffectsKey, PersistentDataType.STRING); if (current == null || current.isBlank()) return; for (String name : current.split(",")) { PotionEffectType type = PotionEffectType.getByName(name); if (type != null) player.removePotionEffect(type); } player.getPersistentDataContainer().remove(appliedEffectsKey); }
    private boolean safeTeleport(Location target) { if (target.getWorld() == null || !target.getWorld().getWorldBorder().isInside(target)) return false; Location feet = target.getBlock().getLocation(); Location head = feet.clone().add(0, 1, 0); return feet.getBlock().isPassable() && head.getBlock().isPassable() && feet.clone().subtract(0, 1, 0).getBlock().getType().isSolid() && !feet.getBlock().isLiquid() && !head.getBlock().isLiquid(); }
    private boolean premium(Player player) { return PremiumGate.hasAccess(player, "BreadOrigins"); }
    private ItemStack originOrb() { return CustomContent.item(this, Material.HEART_OF_THE_SEA, "<light_purple>Origin Orb", 9161); }
    private ItemStack originRelic() { return CustomContent.item(this, Material.AMETHYST_SHARD, "<aqua>Origin Relic", 9162); }
    private void registerRecipes() { CustomContent.shaped(this, "origin_orb", originOrb(), new String[]{"ECE", "CNC", "ECE"}, Map.of('E', Material.ENDER_PEARL, 'C', Material.AMETHYST_SHARD, 'N', Material.NETHER_STAR)); CustomContent.shaped(this, "origin_relic", originRelic(), new String[]{"PDP", "DHD", "PDP"}, Map.of('P', Material.PRISMARINE_SHARD, 'D', Material.DIAMOND, 'H', Material.HEART_OF_THE_SEA)); }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) { return List.of("choose", "menu", "random", "ability", "set", "reset", "reload"); }
}
