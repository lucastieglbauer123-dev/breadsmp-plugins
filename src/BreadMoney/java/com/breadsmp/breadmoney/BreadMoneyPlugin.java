package com.breadsmp.breadmoney;

import com.breadsmp.common.Cooldowns;
import com.breadsmp.common.CustomContent;
import com.breadsmp.common.PremiumGate;
import com.breadsmp.common.Text;
import com.breadsmp.common.Webhooks;
import com.breadsmp.common.YamlStore;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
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
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public final class BreadMoneyPlugin extends JavaPlugin implements Listener, TabExecutor {
    private YamlStore store;
    private NamespacedKey centsKey;
    private NamespacedKey signatureKey;
    private final Cooldowns cooldowns = new Cooldowns();

    @Override public void onEnable() {
        saveDefaultConfig(); store = new YamlStore(this, "data.yml");
        centsKey = new NamespacedKey(this, "cash_cents"); signatureKey = new NamespacedKey(this, "cash_signature");
        registerRecipes();
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("balance") != null) getCommand("balance").setExecutor(this);
        if (getCommand("pay") != null) getCommand("pay").setExecutor(this);
        if (getCommand("cash") != null) getCommand("cash").setExecutor(this);
        if (getCommand("deposit") != null) getCommand("deposit").setExecutor(this);
        if (getCommand("baltop") != null) getCommand("baltop").setExecutor(this);
        if (getCommand("money") != null) getCommand("money").setExecutor(this);
        for (Player player : Bukkit.getOnlinePlayers()) ensure(player);
    }
    @Override public void onDisable() { if (store != null) store.save(); }
    @EventHandler public void onJoin(PlayerJoinEvent event) { ensure(event.getPlayer()); }
    @EventHandler public void onQuit(PlayerQuitEvent event) { store.save(); }

    @EventHandler public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = event.getItem(); if (item == null || !item.hasItemMeta()) return;
        ItemMeta meta = item.getItemMeta(); Long cents = meta.getPersistentDataContainer().get(centsKey, PersistentDataType.LONG); String signature = meta.getPersistentDataContainer().get(signatureKey, PersistentDataType.STRING);
        if (cents == null || signature == null || !signature.equals(sign(cents))) return;
        Player player = event.getPlayer();
        if (!cooldowns.ready(player.getUniqueId(), "deposit")) { Text.send(player, "<yellow>Wait before depositing cash.", Map.of()); return; }
        item.setAmount(item.getAmount() - 1); addBalance(player, cents); cooldowns.set(player.getUniqueId(), "deposit", actionCooldown(player, "deposit")); event.setCancelled(true);
        Text.send(player, "<green>Deposited <white>" + format(cents) + ".", Map.of());
    }

    @EventHandler public void onDeath(PlayerDeathEvent event) {
        if (!getConfig().getBoolean("cash.drop-on-player-death", true)) return;
        long balance = balance(event.getEntity()); long cents = Math.max(0, (long) (balance * getConfig().getDouble("cash.drop-percent", 25.0) / 100.0));
        if (cents <= 0) return; setBalance(event.getEntity(), balance - cents); event.getDrops().add(cashItem(cents));
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            if (command.getName().equalsIgnoreCase("money")) admin(sender, args);
            else sender.sendMessage("Player only.");
            return true;
        }
        switch (command.getName().toLowerCase()) {
            case "balance" -> showBalance(player, args);
            case "pay" -> pay(player, args);
            case "cash" -> withdraw(player, args);
            case "deposit" -> depositAll(player);
            case "baltop" -> top(player);
            case "money" -> admin(player, args);
            default -> { return false; }
        }
        return true;
    }

    private void showBalance(Player player, String[] args) {
        Player target = args.length > 0 ? Bukkit.getPlayerExact(args[0]) : player;
        if (target == null) { Text.send(player, "<red>Player is not online.", Map.of()); return; }
        Text.send(player, "<gray>Balance: <green>" + format(balance(target)), Map.of());
    }
    private void pay(Player sender, String[] args) {
        if (args.length < 2) { Text.send(sender, "<red>Usage: /pay <player> <amount>", Map.of()); return; }
        Player receiver = Bukkit.getPlayerExact(args[0]); long cents = parseAmount(args[1]);
        if (receiver == null || receiver.equals(sender) || cents <= 0) { Text.send(sender, "<red>Invalid payment.", Map.of()); return; }
        long transferLimit = premium(sender) ? getConfig().getLong("premium.max-transfer", Long.MAX_VALUE / 100L) : getConfig().getLong("free.max-transfer", 100L);
        if (cents > transferLimit * 100L) { Text.send(sender, "<yellow>Free mode limits one payment to " + format(transferLimit * 100L) + ".", Map.of()); return; }
        if (!cooldowns.ready(sender.getUniqueId(), "pay")) { Text.send(sender, "<yellow>Wait before paying again.", Map.of()); return; }
        if (balance(sender) < cents) { Text.send(sender, "<red>Insufficient funds.", Map.of()); return; }
        long tax = Math.round(cents * getConfig().getDouble("transfers.tax-percent", 2.0) / 100.0);
        setBalance(sender, balance(sender) - cents); addBalance(receiver, Math.max(0, cents - tax)); cooldowns.set(sender.getUniqueId(), "pay", actionCooldown(sender, "pay"));
        Text.send(sender, "<green>Paid " + receiver.getName() + " <white>" + format(cents) + ".", Map.of());
        Text.broadcast(this, Text.message(this, "broadcasts.large-transfer", "<gold>{sender} paid {receiver} {amount}."), Map.of("sender", sender.getName(), "receiver", receiver.getName(), "amount", format(cents)), PremiumGate.serverHasPremium("BreadMoney"));
        if (PremiumGate.serverHasPremium("BreadMoney")) Webhooks.send(this, getConfig().getString("integrations.discord-webhook", ""), sender.getName() + " paid " + receiver.getName() + " " + format(cents));
    }
    private void withdraw(Player player, String[] args) {
        if (args.length < 1) { Text.send(player, "<red>Usage: /cash <amount>", Map.of()); return; }
        long cents = parseAmount(args[0]);
        long cashLimit = premium(player) ? getConfig().getLong("premium.max-cash", Long.MAX_VALUE / 100L) : getConfig().getLong("free.max-cash", 500L);
        if (cents > cashLimit * 100L) { Text.send(player, "<yellow>Free mode limits one cash note to " + format(cashLimit * 100L) + ".", Map.of()); return; }
        if (cents <= 0 || balance(player) < cents) { Text.send(player, "<red>Insufficient funds.", Map.of()); return; }
        if (!cooldowns.ready(player.getUniqueId(), "cash")) { Text.send(player, "<yellow>Wait before withdrawing cash.", Map.of()); return; }
        setBalance(player, balance(player) - cents); giveOrDrop(player, cashItem(cents)); cooldowns.set(player.getUniqueId(), "cash", actionCooldown(player, "cash"));
    }
    private void depositAll(Player player) {
        if (!cooldowns.ready(player.getUniqueId(), "deposit-all")) { Text.send(player, "<yellow>Wait before depositing again.", Map.of()); return; }
        long total = 0; for (ItemStack item : player.getInventory().getContents()) {
            if (item == null || !item.hasItemMeta()) continue; ItemMeta meta = item.getItemMeta(); Long cents = meta.getPersistentDataContainer().get(centsKey, PersistentDataType.LONG); String signature = meta.getPersistentDataContainer().get(signatureKey, PersistentDataType.STRING);
            if (cents != null && cents > 0 && signature != null && signature.equals(sign(cents))) {
                try { total = Math.addExact(total, Math.multiplyExact(cents, item.getAmount())); item.setAmount(0); }
                catch (ArithmeticException overflow) { Text.send(player, "<red>Your cash total is too large to deposit at once.", Map.of()); break; }
            }
        }
        if (total > 0) { addBalance(player, total); cooldowns.set(player.getUniqueId(), "deposit-all", actionCooldown(player, "deposit")); Text.send(player, "<green>Deposited <white>" + format(total) + ".", Map.of()); }
        else Text.send(player, "<yellow>No valid cash found.", Map.of());
    }
    private void top(Player player) {
        List<String> keys = new ArrayList<>(); if (store.data().getConfigurationSection("players") != null) keys.addAll(store.data().getConfigurationSection("players").getKeys(false));
        keys.sort(Comparator.comparingLong((String key) -> store.data().getLong("players." + key + ".balance", 0)).reversed()); int limit = premium(player) ? getConfig().getInt("leaderboard.size-premium", 100) : getConfig().getInt("leaderboard.size-free", 5);
        for (int i = 0; i < Math.min(limit, keys.size()); i++) { String key = keys.get(i); player.sendMessage(Text.component("<gray>" + (i + 1) + ". <white>" + store.data().getString("players." + key + ".name", key) + " <green>" + format(store.data().getLong("players." + key + ".balance", 0)), Map.of())); }
    }
    private void admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("breadsmp.money.admin")) { Text.send(sender, "<red>You do not have permission.", Map.of()); return; }
        if (args.length < 4 || !args[0].equalsIgnoreCase("admin")) { Text.send(sender, "<gray>/money admin <give|take|set> <player> <amount>", Map.of()); return; }
        Player target = Bukkit.getPlayerExact(args[2]); long amount = parseAmount(args[3]); if (target == null || amount < 0) { Text.send(sender, "<red>Invalid target or amount.", Map.of()); return; }
        long value = switch (args[1].toLowerCase()) { case "give" -> safeAdd(balance(target), amount); case "take" -> Math.max(0, balance(target) - amount); case "set" -> amount; default -> balance(target); }; setBalance(target, value); Text.send(sender, "<green>Balance updated.", Map.of());
    }

    private ItemStack cashItem(long cents) { ItemStack item = new ItemStack(cashMaterial()); ItemMeta meta = item.getItemMeta(); meta.displayName(Text.component(Text.message(this, "cash.display-name", "<green>Cash Note: {amount}").replace("{amount}", format(cents)), Map.of())); meta.setCustomModelData(9121); meta.getPersistentDataContainer().set(centsKey, PersistentDataType.LONG, cents); meta.getPersistentDataContainer().set(signatureKey, PersistentDataType.STRING, sign(cents)); item.setItemMeta(meta); return item; }
    private ItemStack marketTokenItem() { return CustomContent.item(this, Material.GOLD_NUGGET, "<gold>Market Token", 9122); }
    private void registerRecipes() { CustomContent.shaped(this, "market_token", marketTokenItem(), new String[]{"GIG", "INI", "GIG"}, Map.of('G', Material.GOLD_INGOT, 'I', Material.IRON_INGOT, 'N', Material.NETHER_STAR)); }
    private long balance(Player player) { ensure(player); return store.data().getLong("players." + player.getUniqueId() + ".balance", 0); }
    private void setBalance(Player player, long cents) { ensure(player); store.data().set("players." + player.getUniqueId() + ".balance", Math.max(0, cents)); }
    private void addBalance(Player player, long cents) { setBalance(player, safeAdd(balance(player), cents)); }
    private void ensure(Player player) { String path = "players." + player.getUniqueId(); if (!store.data().contains(path + ".balance")) store.data().set(path + ".balance", Math.round(getConfig().getDouble("currency.starting-balance", 0) * 100)); store.data().set(path + ".name", player.getName()); }
    private long parseAmount(String raw) { try { return Math.round(Double.parseDouble(raw) * 100); } catch (NumberFormatException ignored) { return -1; } }
    private String format(long cents) { return getConfig().getString("currency.symbol", "$") + String.format(java.util.Locale.US, "%,.2f", cents / 100.0); }
    private String sign(long cents) { try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((cents + "." + getConfig().getString("cash.secret", "breadsmp-default-secret")).getBytes(StandardCharsets.UTF_8))); } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); } }
    private Material cashMaterial() { Material material = Material.matchMaterial(getConfig().getString("cash.material", "PAPER")); return material == null || !material.isItem() ? Material.PAPER : material; }
    private void giveOrDrop(Player player, ItemStack item) { for (ItemStack leftover : player.getInventory().addItem(item).values()) player.getWorld().dropItemNaturally(player.getLocation(), leftover); }
    private long actionCooldown(Player player, String action) { String path = premium(player) ? "premium." + action + "-cooldown-seconds" : "free." + action + "-cooldown-seconds"; return getConfig().getLong(path, premium(player) ? 10 : 20) * 1000L; }
    private boolean premium(Player player) { return PremiumGate.hasAccess(player, "BreadMoney"); }
    private long safeAdd(long first, long second) { if (second > 0 && first > Long.MAX_VALUE - second) return Long.MAX_VALUE; return Math.max(0, first + second); }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) { return List.of("1", "10", "100", "admin", "give", "take", "set"); }
}
