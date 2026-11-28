package com.breadsmp.breadsteal;

import com.breadsmp.common.Cooldowns;
import com.breadsmp.common.CustomContent;
import com.breadsmp.common.PremiumGate;
import com.breadsmp.common.Text;
import com.breadsmp.common.Webhooks;
import com.breadsmp.common.YamlStore;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class BreadStealPlugin extends JavaPlugin implements Listener, TabExecutor {
    private YamlStore store;
    private NamespacedKey heartKey;
    private NamespacedKey revivalKey;
    private final Cooldowns cooldowns = new Cooldowns();

    @Override public void onEnable() {
        saveDefaultConfig();
        store = new YamlStore(this, "data.yml");
        heartKey = new NamespacedKey(this, "heart_fragment");
        revivalKey = new NamespacedKey(this, "revival_beacon");
        registerRecipes();
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("breadsteal") != null) getCommand("breadsteal").setExecutor(this);
        if (getCommand("hearts") != null) getCommand("hearts").setExecutor(this);
        if (getCommand("withdrawheart") != null) getCommand("withdrawheart").setExecutor(this);
        if (getCommand("revive") != null) getCommand("revive").setExecutor(this);
        if (getCommand("gift") != null) getCommand("gift").setExecutor(this);
        if (getCommand("sethearts") != null) getCommand("sethearts").setExecutor(this);
        for (Player player : Bukkit.getOnlinePlayers()) applyHearts(player);
    }

    @Override public void onDisable() { if (store != null) store.save(); }

    @EventHandler public void onJoin(PlayerJoinEvent event) { profile(event.getPlayer()); applyHearts(event.getPlayer()); }
    @EventHandler public void onRespawn(PlayerRespawnEvent event) { Bukkit.getScheduler().runTask(this, () -> applyHearts(event.getPlayer())); }
    @EventHandler public void onQuit(PlayerQuitEvent event) { savePlayer(event.getPlayer()); store.save(); }

    @EventHandler public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim) || !validKill(victim, killer)) return;
        boolean premium = premium(killer);
        int stolen = premium ? getConfig().getInt("gameplay.hearts-stolen-per-kill", 1) : getConfig().getInt("free.hearts-stolen-per-kill", 1);
        stolen = Math.max(1, Math.min(stolen, premium ? 100 : getConfig().getInt("free.hearts-stolen-per-kill", 1)));
        Map<String, Object> victimProfile = profile(victim);
        Map<String, Object> killerProfile = profile(killer);
        int victimMax = Math.max(getConfig().getInt("gameplay.min-hearts", 1), ((Number) victimProfile.get("max")).intValue() - stolen);
        int victimCurrent = Math.min(((Number) victimProfile.get("current")).intValue(), victimMax);
        int killerMax = Math.min(maxHearts(killer) + stolen, maxConfigured(killer));
        victimProfile.put("max", victimMax);
        victimProfile.put("current", victimCurrent);
        killerProfile.put("max", killerMax);
        killerProfile.put("current", Math.min(((Number) killerProfile.get("current")).intValue() + stolen, killerMax));
        saveProfile(victim, victimProfile);
        saveProfile(killer, killerProfile);
        applyHearts(killer);
        Text.broadcast(this, Text.message(this, "broadcasts.public-kill-message", "<red>{victim} lost {amount} heart(s) to {killer}."),
                Map.of("victim", victim.getName(), "killer", killer.getName(), "amount", stolen), PremiumGate.serverHasPremium("BreadSteal"));
        if (PremiumGate.serverHasPremium("BreadSteal")) Webhooks.send(this, getConfig().getString("integrations.discord-webhook", ""), killer.getName() + " stole " + stolen + " heart(s) from " + victim.getName());
        if (victimCurrent <= getConfig().getInt("gameplay.min-hearts", 1)) {
            Text.broadcast(this, Text.message(this, "broadcasts.elimination-message", "<dark_red>{victim} has been eliminated."),
                    Map.of("victim", victim.getName()), PremiumGate.serverHasPremium("BreadSteal"));
        }
    }

    @EventHandler public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = event.getItem();
        if (item == null || !item.hasItemMeta() || item.getItemMeta() == null) return;
        Integer count = item.getItemMeta().getPersistentDataContainer().get(heartKey, PersistentDataType.INTEGER);
        if (count == null || count <= 0) return;
        Player player = event.getPlayer();
        if (!cooldowns.ready(player.getUniqueId(), "consume")) {
            msg(player, "cooldown", Map.of("seconds", Math.max(1, cooldowns.remaining(player.getUniqueId(), "consume") / 1000)));
            return;
        }
        int max = Math.min(maxHearts(player) + count, maxConfigured(player));
        Map<String, Object> data = profile(player);
        data.put("max", max);
        data.put("current", Math.min(((Number) data.get("current")).intValue() + count, max));
        item.setAmount(item.getAmount() - 1);
        saveProfile(player, data);
        applyHearts(player);
        cooldowns.set(player.getUniqueId(), "consume", cooldown("cooldowns.consume-heart-seconds", player));
        event.setCancelled(true);
        msg(player, "stats", Map.of("current", data.get("current"), "maximum", max));
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase();
        if (!(sender instanceof Player player)) {
            if (name.equals("sethearts") && args.length >= 3) return setHearts(sender, args);
            sender.sendMessage(Component.text("This command requires a player."));
            return true;
        }
        if (name.equals("hearts")) { showHearts(player); return true; }
        if (name.equals("withdrawheart")) { withdraw(player, args); return true; }
        if (name.equals("revive")) { revive(player, args); return true; }
        if (name.equals("gift")) { gift(player, args); return true; }
        if (name.equals("sethearts")) { if (args.length >= 2) setHearts(sender, args); else msg(player, "invalid-amount", Map.of()); return true; }
        if (name.equals("breadsteal")) {
            if (args.length > 0 && args[0].equalsIgnoreCase("reload")) { if (!player.hasPermission("breadsmp.breadsteal.admin.reload")) { msg(player, "no-permission", Map.of()); return true; } reloadConfig(); msg(player, "reload", Map.of()); return true; }
            if (args.length > 0 && args[0].equalsIgnoreCase("top")) { top(player); return true; }
            msg(player, "stats", Map.of("current", currentHearts(player), "maximum", maxHearts(player))); return true;
        }
        return false;
    }

    private boolean setHearts(CommandSender sender, String[] args) {
        if (args.length < 2) return false;
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) { sender.sendMessage(Component.text("Player is not online.")); return true; }
        try {
            int amount = Math.max(getConfig().getInt("gameplay.min-hearts", 1), Integer.parseInt(args[1]));
            Map<String, Object> data = profile(target); data.put("current", amount); data.put("max", amount); saveProfile(target, data); applyHearts(target);
            sender.sendMessage(Component.text("Hearts updated."));
        } catch (NumberFormatException exception) { sender.sendMessage(Component.text("Enter a number.")); }
        return true;
    }

    private void showHearts(Player player) { msg(player, "stats", Map.of("current", currentHearts(player), "maximum", maxHearts(player))); }

    private void withdraw(Player player, String[] args) {
        if (!cooldowns.ready(player.getUniqueId(), "withdraw")) { msg(player, "cooldown", Map.of("seconds", Math.max(1, cooldowns.remaining(player.getUniqueId(), "withdraw") / 1000))); return; }
        int amount = args.length == 0 ? 1 : parse(args[0], 1);
        amount = Math.min(amount, premium(player) ? getConfig().getInt("premium.max-withdraw", 16) : getConfig().getInt("free.max-withdraw", 1));
        Map<String, Object> data = profile(player);
        int maximum = maxHearts(player);
        int minimum = getConfig().getInt("gameplay.min-hearts", 1);
        if (amount <= 0 || maximum - amount < minimum) { msg(player, "invalid-amount", Map.of()); return; }
        data.put("max", maximum - amount); data.put("current", Math.min(currentHearts(player), maximum - amount)); saveProfile(player, data); applyHearts(player);
        player.getInventory().addItem(heartItem(amount));
        cooldowns.set(player.getUniqueId(), "withdraw", cooldown("cooldowns.withdraw-seconds", player));
    }

    private void revive(Player sender, String[] args) {
        if (args.length < 1) { Text.send(sender, "<red>Usage: /revive <player>", Map.of()); return; }
        Player target = Bukkit.getPlayerExact(args[0]); if (target == null) { Text.send(sender, "<red>Player is not online.", Map.of()); return; }
        boolean premium = premium(sender);
        if (!premium && !removeOne(sender, revivalKey)) { msg(sender, "revival-item-required", Map.of()); return; }
        Map<String, Object> data = profile(target); int maximum = ((Number) data.get("max")).intValue(); int current = Math.max(getConfig().getInt("gameplay.min-hearts", 1), Math.min(maximum, getConfig().getInt("gameplay.starting-hearts", 10)));
        data.put("current", current); saveProfile(target, data); applyHearts(target); Text.send(sender, "<green>Player revived.", Map.of()); Text.send(target, "<green>You have been revived.", Map.of());
    }

    private void gift(Player sender, String[] args) {
        if (args.length < 2) { Text.send(sender, "<red>Usage: /gift <player> <hearts>", Map.of()); return; }
        Player target = Bukkit.getPlayerExact(args[0]);
        int amount = parse(args[1], 0);
        if (target == null || target.equals(sender) || amount <= 0) { Text.send(sender, "<red>Invalid target or amount.", Map.of()); return; }
        amount = Math.min(amount, premium(sender) ? getConfig().getInt("premium.max-gift", 8) : getConfig().getInt("free.max-gift", 1));
        if (!cooldowns.ready(sender.getUniqueId(), "gift")) { msg(sender, "cooldown", Map.of("seconds", Math.max(1, cooldowns.remaining(sender.getUniqueId(), "gift") / 1000))); return; }
        Map<String, Object> from = profile(sender), to = profile(target);
        int minimum = getConfig().getInt("gameplay.min-hearts", 1);
        if (((Number) from.get("max")).intValue() - amount < minimum) { Text.send(sender, "<red>You must keep at least " + minimum + " heart(s).", Map.of()); return; }
        int targetMaximum = ((Number) to.get("max")).intValue();
        int moved = Math.min(amount, Math.max(0, maxConfigured(target) - targetMaximum));
        if (moved <= 0) { Text.send(sender, "<red>That player is already at the heart cap.", Map.of()); return; }
        from.put("max", ((Number) from.get("max")).intValue() - moved);
        from.put("current", Math.min(((Number) from.get("current")).intValue(), ((Number) from.get("max")).intValue()));
        to.put("max", targetMaximum + moved); to.put("current", Math.min(((Number) to.get("current")).intValue() + moved, targetMaximum + moved));
        saveProfile(sender, from); saveProfile(target, to); applyHearts(sender); applyHearts(target);
        cooldowns.set(sender.getUniqueId(), "gift", cooldown("cooldowns.gift-seconds", sender));
        Text.send(sender, "<green>Transferred <white>" + moved + " heart(s) <green>to <white>" + target.getName() + ".", Map.of());
        Text.send(target, "<green>You received <white>" + moved + " heart(s) <green>from <white>" + sender.getName() + ".", Map.of());
    }

    private void top(Player player) {
        List<String> keys = new ArrayList<>();
        if (store.data().getConfigurationSection("players") != null) keys.addAll(store.data().getConfigurationSection("players").getKeys(false));
        int visibleCap = premium(player) ? Integer.MAX_VALUE : getConfig().getInt("free.max-hearts", 12);
        keys.sort(Comparator.comparingInt((String key) -> Math.min(visibleCap, store.data().getInt("players." + key + ".max", 0))).reversed());
        int limit = premium(player) ? getConfig().getInt("leaderboard.size-premium", 50) : getConfig().getInt("leaderboard.size-free", 5);
        for (int i = 0; i < Math.min(limit, keys.size()); i++) {
            String key = keys.get(i); String display = store.data().getString("players." + key + ".name", key);
            player.sendMessage(Text.component("<gray>" + (i + 1) + ". <white>" + display + " <red>" + Math.min(visibleCap, store.data().getInt("players." + key + ".max", 0)), Map.of()));
        }
    }

    private boolean validKill(Player victim, Player killer) {
        if (getConfig().getStringList("gameplay.protected-worlds").contains(victim.getWorld().getName())) return false;
        if (victim.getGameMode() == GameMode.CREATIVE || killer.getGameMode() == GameMode.CREATIVE) return false;
        return true;
    }

    private ItemStack heartItem(int amount) {
        ItemStack item = new ItemStack(Material.NETHER_STAR);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Text.component(Text.message(this, "items.heart-name", "<red>Heart Fragment"), Map.of()));
        meta.setCustomModelData(9101);
        meta.getPersistentDataContainer().set(heartKey, PersistentDataType.INTEGER, amount);
        item.setItemMeta(meta); item.setAmount(1); return item;
    }

    private ItemStack revivalBeaconItem() {
        ItemStack item = CustomContent.item(this, Material.BEACON, "<dark_red>Revival Beacon", 9102);
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(revivalKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private void registerRecipes() {
        CustomContent.shaped(this, "heart", heartItem(1), new String[]{"FTF", "TDT", "FTF"}, Map.of('F', Material.RED_DYE, 'T', Material.TOTEM_OF_UNDYING, 'D', Material.DIAMOND));
        CustomContent.shaped(this, "revival_beacon", revivalBeaconItem(), new String[]{"ETE", "TBT", "ESE"}, Map.of('E', Material.EMERALD_BLOCK, 'T', Material.NETHERITE_INGOT, 'B', Material.BEACON, 'S', Material.NETHER_STAR));
    }

    private Map<String, Object> profile(Player player) {
        String path = "players." + player.getUniqueId();
        Map<String, Object> result = new HashMap<>();
        result.put("current", store.data().getInt(path + ".current", getConfig().getInt("gameplay.starting-hearts", 10)));
        result.put("max", store.data().getInt(path + ".max", getConfig().getInt("gameplay.starting-max-hearts", 10)));
        result.put("name", player.getName());
        return result;
    }

    private void savePlayer(Player player) {
        saveProfile(player, profile(player));
    }

    private void saveProfile(Player player, Map<String, Object> data) {
        String path = "players." + player.getUniqueId();
        store.data().set(path + ".current", data.get("current")); store.data().set(path + ".max", data.get("max")); store.data().set(path + ".name", player.getName());
    }

    private void applyHearts(Player player) {
        Map<String, Object> data = profile(player);
        int configuredMaximum = maxConfigured(player);
        int maximum = Math.max(getConfig().getInt("gameplay.min-hearts", 1), Math.min(configuredMaximum, ((Number) data.get("max")).intValue()));
        int current = Math.max(getConfig().getInt("gameplay.min-hearts", 1), Math.min(maximum, ((Number) data.get("current")).intValue()));
        if (maximum != ((Number) data.get("max")).intValue() || current != ((Number) data.get("current")).intValue()) {
            data.put("max", maximum); data.put("current", current); saveProfile(player, data);
        }
        double maxHealth = Math.max(2.0, maximum * 2.0);
        AttributeInstance attribute = player.getAttribute(Attribute.GENERIC_MAX_HEALTH);
        if (attribute != null) { attribute.setBaseValue(maxHealth); player.setHealth(Math.min(attribute.getValue(), Math.max(1.0, current * 2.0))); }
    }

    private int currentHearts(Player player) { return ((Number) profile(player).get("current")).intValue(); }
    private int maxHearts(Player player) { return ((Number) profile(player).get("max")).intValue(); }
    private int maxConfigured(Player player) { return premium(player) ? getConfig().getInt("gameplay.max-hearts", 40) : getConfig().getInt("free.max-hearts", 12); }
    private long cooldown(String path, Player player) { double multiplier = premium(player) ? 1.0 : 2.0; return (long) (getConfig().getLong(path, 2) * 1000 * multiplier); }
    private boolean premium(Player player) { return PremiumGate.hasAccess(player, "BreadSteal"); }
    private boolean removeOne(Player player, NamespacedKey key) {
        for (ItemStack item : player.getInventory().getContents()) {
            if (item == null || !item.hasItemMeta()) continue;
            if (item.getItemMeta().getPersistentDataContainer().has(key, PersistentDataType.BYTE)) { item.setAmount(item.getAmount() - 1); return true; }
        }
        return false;
    }
    private int parse(String value, int fallback) { try { return Integer.parseInt(value); } catch (NumberFormatException ignored) { return fallback; } }
    private void msg(Player player, String key, Map<String, ?> values) { Text.send(player, Text.message(this, "messages." + key, "<gray>" + key), values); }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) { return List.of("reload", "top", "1"); }
}
