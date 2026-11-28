package com.breadsmp.breadlands;

import com.breadsmp.common.Cooldowns;
import com.breadsmp.common.CustomContent;
import com.breadsmp.common.PremiumGate;
import com.breadsmp.common.Text;
import com.breadsmp.common.Webhooks;
import com.breadsmp.common.YamlStore;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class BreadLandsPlugin extends JavaPlugin implements Listener, TabExecutor {
    private YamlStore store;
    private final Cooldowns cooldowns = new Cooldowns();

    @Override public void onEnable() {
        saveDefaultConfig(); store = new YamlStore(this, "data.yml");
        registerRecipes();
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("land") != null) getCommand("land").setExecutor(this);
        if (getCommand("lands") != null) getCommand("lands").setExecutor(this);
    }
    @Override public void onDisable() { if (store != null) store.save(); }

    @EventHandler public void onBreak(BlockBreakEvent event) { if (getConfig().getBoolean("protection.block-break", true) && !canBuild(event.getPlayer(), event.getBlock().getChunk())) event.setCancelled(true); }
    @EventHandler public void onPlace(BlockPlaceEvent event) { if (getConfig().getBoolean("protection.block-place", true) && !canBuild(event.getPlayer(), event.getBlock().getChunk())) event.setCancelled(true); }
    @EventHandler public void onInteract(PlayerInteractEvent event) { if (event.getClickedBlock() != null && !canAccess(event.getPlayer(), event.getClickedBlock().getChunk()) && event.getClickedBlock().getType().isInteractable() && getConfig().getBoolean("protection.container-access", true)) event.setCancelled(true); }
    @EventHandler public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim) || !(event.getDamager() instanceof Player attacker)) return;
        String id = claimId(victim.getLocation().getChunk()); if (id == null || !store.data().contains("claims." + id)) return;
        if (!store.data().getBoolean("claims." + id + ".flags.pvp", false)) event.setCancelled(true);
    }
    @EventHandler public void onExplode(EntityExplodeEvent event) { if (getConfig().getBoolean("protection.explosions", true)) event.blockList().removeIf(block -> isClaimed(block.getChunk())); }
    @EventHandler public void onBlockExplode(BlockExplodeEvent event) { if (getConfig().getBoolean("protection.explosions", true)) event.blockList().removeIf(block -> isClaimed(block.getChunk())); }
    @EventHandler public void onPiston(BlockPistonExtendEvent event) { if (getConfig().getBoolean("protection.pistons", true) && event.getBlocks().stream().anyMatch(block -> isClaimed(block.getRelative(event.getDirection()).getChunk()))) event.setCancelled(true); }
    @EventHandler public void onPiston(BlockPistonRetractEvent event) { if (getConfig().getBoolean("protection.pistons", true) && event.getBlocks().stream().anyMatch(block -> isClaimed(block.getChunk()))) event.setCancelled(true); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { sender.sendMessage("Player only."); return true; }
        if (command.getName().equalsIgnoreCase("lands")) { if (args.length > 0 && args[0].equalsIgnoreCase("top")) top(player); else Text.send(player, "<gray>Use /lands top.", Map.of()); return true; }
        String sub = args.length == 0 ? "info" : args[0].toLowerCase();
        switch (sub) {
            case "claim" -> claim(player);
            case "unclaim" -> unclaim(player);
            case "trust" -> trust(player, args, true);
            case "untrust" -> trust(player, args, false);
            case "flag" -> flag(player, args);
            case "map" -> map(player);
            case "info" -> info(player);
            case "reload" -> { if (!player.hasPermission("breadsmp.lands.admin")) { Text.send(player, "<red>You do not have permission.", Map.of()); break; } reloadConfig(); Text.send(player, "<green>Configuration reloaded.", Map.of()); }
            default -> Text.send(player, "<gray>/land claim, unclaim, trust, untrust, flag, map, info", Map.of());
        }
        return true;
    }

    private void claim(Player player) {
        if (!ready(player, "claim")) return;
        Chunk chunk = player.getLocation().getChunk(); String id = claimId(chunk); if (id == null) return;
        if (store.data().contains("claims." + id)) { Text.send(player, "<red>This chunk is already claimed.", Map.of()); return; }
        int owned = ownedChunks(player.getUniqueId()); int max = premium(player) ? getConfig().getInt("claiming.max-claims-per-player", 8) : getConfig().getInt("free.max-claims-per-player", 1);
        if (owned >= max) { Text.send(player, "<red>You reached your claim limit.", Map.of()); return; }
        String path = "claims." + id; store.data().set(path + ".owner", player.getUniqueId().toString()); store.data().set(path + ".owner-name", player.getName()); store.data().set(path + ".members", new ArrayList<>()); store.data().set(path + ".flags.pvp", false); store.save();
        cooldowns.set(player.getUniqueId(), "claim", claimCooldown(player));
        Text.broadcast(this, Text.message(this, "broadcasts.claim", "<green>{owner} claimed a chunk."), Map.of("owner", player.getName(), "area", 1), PremiumGate.serverHasPremium("BreadLands"));
        if (PremiumGate.serverHasPremium("BreadLands")) Webhooks.send(this, getConfig().getString("integrations.discord-webhook", ""), player.getName() + " claimed " + id);
    }
    private void unclaim(Player player) {
        String id = claimId(player.getLocation().getChunk()); if (!owns(player, id)) { Text.send(player, "<red>You do not own this land.", Map.of()); return; } store.data().set("claims." + id, null); store.save(); Text.send(player, "<green>Land unclaimed.", Map.of());
    }
    private void trust(Player player, String[] args, boolean add) {
        if (args.length < 2) { Text.send(player, "<red>Usage: /land trust <player>", Map.of()); return; }
        String id = claimId(player.getLocation().getChunk()); if (!owns(player, id)) { Text.send(player, "<red>You do not own this land.", Map.of()); return; }
        Player target = Bukkit.getPlayerExact(args[1]); if (target == null) { Text.send(player, "<red>Player is not online.", Map.of()); return; }
        List<String> members = store.data().getStringList("claims." + id + ".members"); if (add && !members.contains(target.getUniqueId().toString())) { int limit = premium(player) ? getConfig().getInt("premium.max-trusted-per-claim", 25) : getConfig().getInt("free.max-trusted-per-claim", 1); if (members.size() >= limit) { Text.send(player, "<yellow>Your tier allows " + limit + " trusted player(s) per claim.", Map.of()); return; } members.add(target.getUniqueId().toString()); } if (!add) members.remove(target.getUniqueId().toString()); store.data().set("claims." + id + ".members", members); store.save(); Text.send(player, add ? "<green>Player trusted." : "<yellow>Player untrusted.", Map.of());
    }
    private void flag(Player player, String[] args) {
        if (args.length < 3) { Text.send(player, "<red>Usage: /land flag <pvp> <on|off>", Map.of()); return; }
        String id = claimId(player.getLocation().getChunk()); if (!owns(player, id)) { Text.send(player, "<red>You do not own this land.", Map.of()); return; }
        if (!args[1].equalsIgnoreCase("pvp")) { Text.send(player, "<yellow>Available flag: pvp. More flags are premium roadmap content.", Map.of()); return; }
        boolean value = args[2].equalsIgnoreCase("on"); store.data().set("claims." + id + ".flags.pvp", value); store.save(); Text.send(player, "<green>Flag updated.", Map.of());
    }
    private void map(Player player) { Chunk chunk = player.getLocation().getChunk(); Text.send(player, "<green>Current chunk: <white>" + chunk.getX() + ", " + chunk.getZ() + " <gray>owner: <white>" + owner(chunk), Map.of()); if (!player.getInventory().containsAtLeast(claimMarker(), 1)) player.getInventory().addItem(claimMarker()); }
    private void info(Player player) { Chunk chunk = player.getLocation().getChunk(); String id = claimId(chunk); if (id == null || !store.data().contains("claims." + id)) { Text.send(player, "<gray>This is wilderness.", Map.of()); return; } Text.send(player, "<green>Land owned by <white>" + store.data().getString("claims." + id + ".owner-name", "unknown") + " <gray>members: <white>" + store.data().getStringList("claims." + id + ".members").size(), Map.of()); }
    private void top(Player player) { Map<String, Integer> counts = new java.util.HashMap<>(); if (store.data().getConfigurationSection("claims") != null) for (String id : store.data().getConfigurationSection("claims").getKeys(false)) { String owner = store.data().getString("claims." + id + ".owner", ""); counts.put(owner, counts.getOrDefault(owner, 0) + 1); } List<String> owners = new ArrayList<>(counts.keySet()); owners.sort((a, b) -> Integer.compare(counts.get(b), counts.get(a))); int limit = premium(player) ? getConfig().getInt("leaderboard.size-premium", 100) : getConfig().getInt("leaderboard.size-free", 5); for (int i = 0; i < Math.min(limit, owners.size()); i++) { String owner = owners.get(i); String name = store.data().getString("claims." + firstClaim(owner) + ".owner-name", owner); Text.send(player, "<gray>" + (i + 1) + ". <white>" + name + " <green>" + counts.get(owner) + " chunk(s)", Map.of()); } }

    private boolean canBuild(Player player, Chunk chunk) { if (player.isOp()) return true; String id = claimId(chunk); return id == null || !store.data().contains("claims." + id) || owns(player, id) || store.data().getStringList("claims." + id + ".members").contains(player.getUniqueId().toString()); }
    private boolean canAccess(Player player, Chunk chunk) { if (player.isOp()) return true; String id = claimId(chunk); return id == null || !store.data().contains("claims." + id) || owns(player, id) || store.data().getStringList("claims." + id + ".members").contains(player.getUniqueId().toString()); }
    private boolean owns(Player player, String id) { return id != null && player.getUniqueId().toString().equals(store.data().getString("claims." + id + ".owner", "")); }
    private boolean isWilderness(Chunk chunk) { return !isClaimed(chunk); }
    private boolean isClaimed(Chunk chunk) { String id = claimId(chunk); return id != null && store.data().contains("claims." + id); }
    private String owner(Chunk chunk) { String id = claimId(chunk); return id == null ? "none" : store.data().getString("claims." + id + ".owner-name", "none"); }
    private String claimId(Chunk chunk) { if (chunk == null || getConfig().getStringList("worlds.disabled").contains(chunk.getWorld().getName())) return null; return chunk.getWorld().getName() + ":" + chunk.getX() + ":" + chunk.getZ(); }
    private ItemStack claimMarker() { return CustomContent.item(this, Material.MAP, "<green>Claim Marker", 9131); }
    private ItemStack landPermit() { return CustomContent.item(this, Material.PAPER, "<aqua>Land Permit", 9132); }
    private void registerRecipes() { CustomContent.shaped(this, "claim_marker", claimMarker(), new String[]{"IPI", "PCP", "IPI"}, Map.of('I', Material.IRON_INGOT, 'P', Material.PAPER, 'C', Material.COMPASS)); CustomContent.shaped(this, "land_permit", landPermit(), new String[]{"DDD", "PGE", "DDD"}, Map.of('D', Material.DIAMOND, 'P', Material.PAPER, 'G', Material.GOLD_INGOT, 'E', Material.EMERALD)); }
    private int ownedChunks(UUID owner) { int count = 0; if (store.data().getConfigurationSection("claims") == null) return 0; for (String id : store.data().getConfigurationSection("claims").getKeys(false)) if (owner.toString().equals(store.data().getString("claims." + id + ".owner"))) count++; return count; }
    private boolean ready(Player player, String key) { long remaining = cooldowns.remaining(player.getUniqueId(), key); if (remaining > 0) { Text.send(player, "<yellow>Wait " + Math.max(1, remaining / 1000) + "s.", Map.of()); return false; } return true; }
    private long claimCooldown(Player player) { return (premium(player) ? getConfig().getLong("claiming.claim-cooldown-seconds", 10) : getConfig().getLong("free.claim-cooldown-seconds", 30)) * 1000L; }
    private boolean premium(Player player) { return PremiumGate.hasAccess(player, "BreadLands"); }
    private String firstClaim(String owner) { if (store.data().getConfigurationSection("claims") != null) for (String id : store.data().getConfigurationSection("claims").getKeys(false)) if (owner.equals(store.data().getString("claims." + id + ".owner", ""))) return id; return ""; }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) { return List.of("claim", "unclaim", "trust", "untrust", "flag", "map", "info", "top"); }
}
