package com.breadsmp.breadanarchy;

import com.breadsmp.common.PremiumGate;
import com.breadsmp.common.CustomContent;
import com.breadsmp.common.Text;
import com.breadsmp.common.Webhooks;
import com.breadsmp.common.YamlStore;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class BreadAnarchyPlugin extends JavaPlugin implements Listener, TabExecutor {
    private YamlStore store;
    private File activityLog;
    private String activeEvent;
    private long eventEndsAt;
    private final Random random = new Random();
    private final java.util.Map<UUID, UUID> pendingTeleports = new java.util.HashMap<>();
    private final Map<UUID, Long> teleportExpiry = new HashMap<>();
    private final Map<UUID, Long> teleportCooldowns = new HashMap<>();
    private final ExecutorService logWriter = Executors.newSingleThreadExecutor(r -> { Thread thread = new Thread(r, "BreadAnarchy-log"); thread.setDaemon(true); return thread; });

    @Override public void onEnable() {
        saveDefaultConfig(); store = new YamlStore(this, "data.yml"); activityLog = new File(getDataFolder(), "activity.log");
        registerRecipes();
        getServer().getPluginManager().registerEvents(this, this); if (getCommand("anarchy") != null) getCommand("anarchy").setExecutor(this);
        trimActivityLog();
        if (getConfig().getBoolean("chaos-events.enabled", true)) {
            long interval = Math.max(20L, getConfig().getLong("chaos-events.interval-minutes", 60) * 60L * 20L);
            Bukkit.getScheduler().runTaskTimer(this, () -> { if (activeEvent == null) startRandomEvent(); }, interval, interval);
        }
    }
    @Override public void onDisable() { if (store != null) store.save(); logWriter.shutdown(); try { logWriter.awaitTermination(3, TimeUnit.SECONDS); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); } }
    @EventHandler public void onJoin(PlayerJoinEvent event) { if (activeEvent != null && eventEndsAt > System.currentTimeMillis()) Text.send(event.getPlayer(), "<red>Chaos event active: <white>" + activeEvent, Map.of()); }
    @EventHandler public void onBreak(BlockBreakEvent event) { record(event.getPlayer(), "BREAK", event.getBlock().getLocation(), event.getBlock().getType(), Material.AIR); increment(event.getPlayer(), "blocks-broken"); }
    @EventHandler public void onPlace(BlockPlaceEvent event) { record(event.getPlayer(), "PLACE", event.getBlock().getLocation(), event.getBlockReplacedState().getType(), event.getBlock().getType()); increment(event.getPlayer(), "blocks-placed"); }
    @EventHandler public void onExplosion(EntityExplodeEvent event) { if (!getConfig().getBoolean("tracking.enabled", true)) return; Location location = event.getLocation(); append("EXPLODE|" + location.getWorld().getName() + "|" + location.getBlockX() + "|" + location.getBlockY() + "|" + location.getBlockZ()); }
    @EventHandler public void onDoubleDrops(BlockDropItemEvent event) { if (!"double-drops".equals(activeEvent)) return; for (ItemStack drop : event.getItems().stream().map(item -> item.getItemStack().clone()).toList()) event.getBlock().getWorld().dropItemNaturally(event.getBlock().getLocation(), drop); }
    @EventHandler public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity(); Player killer = victim.getKiller(); if (killer == null) return; String path = "bounties." + victim.getUniqueId(); double bounty = store.data().getDouble(path + ".amount", 0); if (bounty <= 0) return;
        store.data().set(path, null); store.data().set("stats." + killer.getUniqueId() + ".bounty-claims", store.data().getInt("stats." + killer.getUniqueId() + ".bounty-claims", 0) + 1); store.save(); Text.broadcast(this, "<gold>{killer} claimed a bounty on {victim} worth {amount}.", Map.of("killer", killer.getName(), "victim", victim.getName(), "amount", String.format(java.util.Locale.US, "%.2f", bounty)), PremiumGate.serverHasPremium("BreadAnarchy"));
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) { Text.send(sender, "<gray>/anarchy status, events, event start <name>, log <player>, rollback <player> <time>, bounty <player> <amount>", Map.of()); return true; }
        switch (args[0].toLowerCase()) {
            case "status" -> Text.send(sender, activeEvent == null ? "<gray>No chaos event is active." : "<red>Active event: <white>" + activeEvent, Map.of());
            case "events" -> Text.send(sender, "<gray>Available: <white>meteor-shower, mob-rush, unstable-gravity, double-drops", Map.of());
            case "event" -> { if (args.length > 2 && args[1].equalsIgnoreCase("start") && sender.hasPermission("breadsmp.anarchy.admin.events")) startEvent(args[2]); else Text.send(sender, "<red>Usage: /anarchy event start <meteor-shower|mob-rush|unstable-gravity|double-drops>", Map.of()); }
            case "log" -> { if (sender.hasPermission("breadsmp.anarchy.log")) log(sender, args); else Text.send(sender, "<red>You do not have permission.", Map.of()); }
            case "rollback" -> { if (sender.hasPermission("breadsmp.anarchy.admin.rollback")) rollback(sender, args); else Text.send(sender, "<red>You do not have permission.", Map.of()); }
            case "bounty" -> bounty(sender, args);
            case "sethome" -> setHome(sender, args);
            case "home" -> home(sender, args);
            case "tpa" -> tpa(sender, args);
            case "tpaccept" -> tpAccept(sender);
            case "reload" -> { if (!sender.hasPermission("breadsmp.anarchy.admin.reload")) { Text.send(sender, "<red>You do not have permission.", Map.of()); break; } reloadConfig(); Text.send(sender, "<green>Configuration reloaded.", Map.of()); }
            default -> Text.send(sender, "<red>Unknown anarchy command.", Map.of());
        }
        return true;
    }

    private void startRandomEvent() { List<String> events = List.of("meteor-shower", "mob-rush", "unstable-gravity", "double-drops"); startEvent(events.get(random.nextInt(events.size()))); }
    private void startEvent(String event) {
        if (!getConfig().getBoolean("chaos-events.enabled", true) || activeEvent != null) return;
        if (!List.of("meteor-shower", "mob-rush", "unstable-gravity", "double-drops").contains(event.toLowerCase())) return;
        activeEvent = event.toLowerCase(); long duration = getConfig().getLong("chaos-events.events." + activeEvent + ".duration-seconds", 30); eventEndsAt = System.currentTimeMillis() + duration * 1000L;
        Text.broadcast(this, Text.message(this, "broadcasts.event-start", "<red>Chaos event {event} started."), Map.of("event", event, "location", "the wilderness"), PremiumGate.serverHasPremium("BreadAnarchy"));
        if (PremiumGate.serverHasPremium("BreadAnarchy")) Webhooks.send(this, getConfig().getString("integrations.discord-webhook", ""), "Chaos event started: " + event);
        if (activeEvent.equals("mob-rush")) for (Player player : Bukkit.getOnlinePlayers()) for (int i = 0; i < (premium(player) ? 5 : 2); i++) player.getWorld().spawnEntity(player.getLocation().add(random.nextInt(9) - 4, 0, random.nextInt(9) - 4), EntityType.ZOMBIE);
        if (activeEvent.equals("unstable-gravity")) for (Player player : Bukkit.getOnlinePlayers()) player.addPotionEffect(new org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.JUMP_BOOST, (int) (duration * 20L), 1, true, false));
        Bukkit.getScheduler().runTaskLater(this, () -> activeEvent = null, duration * 20L);
    }
    private void rollback(CommandSender sender, String[] args) {
        if (args.length < 3) { Text.send(sender, "<red>Usage: /anarchy rollback <player> <seconds>", Map.of()); return; }
        long seconds; try { seconds = Math.max(1, Math.min(86400, Long.parseLong(args[2]))); } catch (NumberFormatException exception) { Text.send(sender, "<red>Seconds must be a number.", Map.of()); return; }
        if (!Files.exists(activityLog.toPath())) { Text.send(sender, "<yellow>No activity log exists.", Map.of()); return; }
        long cutoff = System.currentTimeMillis() - seconds * 1000L; int changed = 0;
        try {
            for (String line : Files.readAllLines(activityLog.toPath())) {
                String[] fields = line.split("\\|", -1); if (fields.length < 10 || !fields[0].matches("\\d+") || Long.parseLong(fields[0]) < cutoff || !fields[2].equalsIgnoreCase(args[1])) continue;
                World world = Bukkit.getWorld(fields[4]); if (world == null) continue;
                Material oldMaterial = Material.matchMaterial(fields[8]); Material newMaterial = Material.matchMaterial(fields[9]); if (oldMaterial == null || newMaterial == null) continue;
                org.bukkit.block.Block block = world.getBlockAt(Integer.parseInt(fields[5]), Integer.parseInt(fields[6]), Integer.parseInt(fields[7]));
                if ("BREAK".equals(fields[3]) && block.getType() == newMaterial) { block.setType(oldMaterial, false); changed++; }
                else if ("PLACE".equals(fields[3]) && block.getType() == newMaterial) { block.setType(oldMaterial, false); changed++; }
            }
        } catch (IOException | NumberFormatException exception) { Text.send(sender, "<red>Could not complete rollback: " + exception.getMessage(), Map.of()); return; }
        Text.send(sender, "<green>Rollback restored <white>" + changed + " <green>block(s).", Map.of());
    }
    private void log(CommandSender sender, String[] args) { if (args.length < 2) { Text.send(sender, "<red>Usage: /anarchy log <player>", Map.of()); return; } try { List<String> lines = Files.exists(activityLog.toPath()) ? Files.readAllLines(activityLog.toPath()) : List.of(); int shown = 0; int limit = sender.hasPermission("breadsmp.anarchy.admin.rollback") ? 50 : 10; for (int i = lines.size() - 1; i >= 0 && shown < limit; i--) if (lines.get(i).contains(args[1])) { sender.sendMessage(Text.component("<gray>" + lines.get(i), Map.of())); shown++; } } catch (IOException exception) { Text.send(sender, "<red>Could not read activity log.", Map.of()); } }
    private void bounty(CommandSender sender, String[] args) { if (!(sender instanceof Player player) || args.length < 3) { Text.send(sender, "<red>Usage: /anarchy bounty <player> <amount>", Map.of()); return; } Player target = Bukkit.getPlayerExact(args[1]); double amount; try { amount = Double.parseDouble(args[2]); } catch (NumberFormatException exception) { amount = -1; } double max = premium(player) ? getConfig().getDouble("premium.max-bounty", 1000000) : getConfig().getDouble("free.max-bounty", 500); if (target == null || amount < getConfig().getDouble("bounties.minimum", 100) || amount > max) { Text.send(player, "<red>Invalid bounty. Free mode caps bounties at " + max + ".", Map.of()); return; } String path = "bounties." + target.getUniqueId(); store.data().set(path + ".amount", amount); store.data().set(path + ".placer", player.getUniqueId().toString()); store.save(); Text.broadcast(this, "<gold>{placer} placed a bounty on {target}.", Map.of("placer", player.getName(), "target", target.getName()), PremiumGate.serverHasPremium("BreadAnarchy")); }
    private void setHome(CommandSender sender, String[] args) { if (!(sender instanceof Player player)) return; String name = args.length > 1 ? args[1].toLowerCase() : "home"; String path = "homes." + player.getUniqueId() + "." + name; if (!store.data().contains(path) && homeCount(player) >= (premium(player) ? getConfig().getInt("premium.max-homes", 5) : getConfig().getInt("free.max-homes", 1))) { Text.send(player, "<yellow>Free mode allows one home.", Map.of()); return; } Location location = player.getLocation(); store.data().set(path + ".world", location.getWorld().getName()); store.data().set(path + ".x", location.getX()); store.data().set(path + ".y", location.getY()); store.data().set(path + ".z", location.getZ()); store.data().set(path + ".yaw", (double) location.getYaw()); store.data().set(path + ".pitch", (double) location.getPitch()); store.save(); Text.send(player, "<green>Home saved as <white>" + name + ".", Map.of()); }
    private void home(CommandSender sender, String[] args) { if (!(sender instanceof Player player)) return; String name = args.length > 1 ? args[1].toLowerCase() : "home"; String path = "homes." + player.getUniqueId() + "." + name; World world = Bukkit.getWorld(store.data().getString(path + ".world", "")); if (world == null || !store.data().contains(path + ".x")) { Text.send(player, "<red>That home does not exist.", Map.of()); return; } Location location = new Location(world, store.data().getDouble(path + ".x"), store.data().getDouble(path + ".y"), store.data().getDouble(path + ".z"), (float) store.data().getDouble(path + ".yaw"), (float) store.data().getDouble(path + ".pitch")); player.teleport(location); Text.send(player, "<green>Teleported home.", Map.of()); }
    private void tpa(CommandSender sender, String[] args) { if (!(sender instanceof Player player) || args.length < 2) { Text.send(sender, "<red>Usage: /anarchy tpa <player>", Map.of()); return; } Player target = Bukkit.getPlayerExact(args[1]); if (target == null || target.equals(player)) { Text.send(player, "<red>Invalid target.", Map.of()); return; } long remaining = teleportCooldowns.getOrDefault(player.getUniqueId(), 0L) - System.currentTimeMillis(); if (remaining > 0) { Text.send(player, "<yellow>Wait " + Math.max(1, remaining / 1000) + "s before another request.", Map.of()); return; } pendingTeleports.put(target.getUniqueId(), player.getUniqueId()); teleportExpiry.put(target.getUniqueId(), System.currentTimeMillis() + 60_000L); teleportCooldowns.put(player.getUniqueId(), System.currentTimeMillis() + (premium(player) ? 10_000L : 60_000L)); Text.send(player, "<green>Teleport request sent.", Map.of()); Text.send(target, "<yellow>" + player.getName() + " requested to teleport. Use /anarchy tpaccept.", Map.of()); }
    private void tpAccept(CommandSender sender) { if (!(sender instanceof Player target)) return; UUID requesterId = pendingTeleports.remove(target.getUniqueId()); Long expiry = teleportExpiry.remove(target.getUniqueId()); Player requester = requesterId == null || expiry == null || expiry < System.currentTimeMillis() ? null : Bukkit.getPlayer(requesterId); if (requester == null) { Text.send(target, "<red>No pending teleport request.", Map.of()); return; } requester.teleport(target.getLocation()); Text.send(requester, "<green>Teleport accepted.", Map.of()); Text.send(target, "<green>Teleport accepted.", Map.of()); }
    private ItemStack chaosShard() { return CustomContent.item(this, Material.AMETHYST_SHARD, "<red>Chaos Shard", 9151); }
    private ItemStack bountyContract() { return CustomContent.item(this, Material.PAPER, "<dark_red>Bounty Contract", 9152); }
    private void registerRecipes() { CustomContent.shaped(this, "chaos_shard", chaosShard(), new String[]{"RNR", "NAN", "RNR"}, Map.of('R', Material.REDSTONE, 'N', Material.NETHERITE_SCRAP, 'A', Material.AMETHYST_BLOCK)); CustomContent.shaped(this, "bounty_contract", bountyContract(), new String[]{"PPP", "PGP", "PPP"}, Map.of('P', Material.PAPER, 'G', Material.GOLD_INGOT)); }
    private void record(Player player, String type, Location location, Material oldMaterial, Material newMaterial) { if (!getConfig().getBoolean("tracking.enabled", true)) return; String safeName = player.getName().replace("|", ""); append(System.currentTimeMillis() + "|" + player.getUniqueId() + "|" + safeName + "|" + type + "|" + location.getWorld().getName() + "|" + location.getBlockX() + "|" + location.getBlockY() + "|" + location.getBlockZ() + "|" + oldMaterial.name() + "|" + newMaterial.name()); }
    private void append(String line) { logWriter.submit(() -> { try { if (!activityLog.getParentFile().exists()) activityLog.getParentFile().mkdirs(); Files.writeString(activityLog.toPath(), line + System.lineSeparator(), StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND); } catch (IOException exception) { getLogger().warning("Could not write activity log: " + exception.getMessage()); } }); }
    private void increment(Player player, String key) { String path = "stats." + player.getUniqueId() + "." + key; store.data().set(path, store.data().getInt(path, 0) + 1); }
    private int homeCount(Player player) { String path = "homes." + player.getUniqueId(); return store.data().getConfigurationSection(path) == null ? 0 : store.data().getConfigurationSection(path).getKeys(false).size(); }
    private boolean premium(Player player) { return PremiumGate.hasAccess(player, "BreadAnarchy"); }
    private void trimActivityLog() { if (!Files.exists(activityLog.toPath())) return; long cutoff = System.currentTimeMillis() - getConfig().getLong("tracking.retention-days", 14) * 86400_000L; try { List<String> kept = Files.readAllLines(activityLog.toPath()).stream().filter(line -> { String[] fields = line.split("\\|", -1); return fields.length > 0 && (!fields[0].matches("\\d+") || Long.parseLong(fields[0]) >= cutoff); }).toList(); Files.write(activityLog.toPath(), kept, StandardCharsets.UTF_8); } catch (IOException exception) { getLogger().warning("Could not trim activity log: " + exception.getMessage()); } }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) { return List.of("status", "events", "event", "start", "log", "rollback", "bounty", "sethome", "home", "tpa", "tpaccept", "reload"); }
}
