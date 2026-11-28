package com.breadsmp.valenessentials;

import com.breadsmp.common.Text;
import com.breadsmp.common.YamlStore;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class ValeEssentialsPlugin extends JavaPlugin implements Listener, TabExecutor {
    private static final String FEATURE_PREFIX = "features.";
    private static final List<String> FEATURE_NAMES = List.of("tpa", "trade", "rtp", "homes", "warps", "spawn");
    private static final List<Integer> LEFT_TRADE_SLOTS = List.of(0, 1, 2, 3, 4, 5, 6, 7, 8);
    private static final List<Integer> RIGHT_TRADE_SLOTS = List.of(45, 46, 47, 48, 49, 50, 51, 52, 53);

    private final Map<UUID, TeleportRequest> teleportRequests = new HashMap<>();
    private final Map<UUID, TradeSession> trades = new HashMap<>();
    private final Set<TradeSession> activeTrades = new HashSet<>();
    private final Map<String, Long> cooldowns = new HashMap<>();
    private final Map<UUID, BukkitTask> pendingTeleports = new HashMap<>();
    private final LinkedHashSet<UUID> rtpPool = new LinkedHashSet<>();

    private YamlStore store;
    private BukkitTask poolCountdownTask;
    private BukkitTask cleanupTask;
    @Override
    public void onEnable() {
        saveDefaultConfig();
        store = new YamlStore(this, "data.yml");
        validateConfig();

        getServer().getPluginManager().registerEvents(this, this);
        for (String commandName : List.of(
                "valeessentials", "tpa", "tpahere", "tpaccept", "tpdeny", "trade",
                "rtp", "sethome", "home", "delhome", "homes", "setwarp", "warp",
                "delwarp", "warps", "spawn", "setspawn")) {
            if (getCommand(commandName) != null) {
                getCommand(commandName).setExecutor(this);
                getCommand(commandName).setTabCompleter(this);
            }
        }

        cleanupTask = Bukkit.getScheduler().runTaskTimer(this, this::cleanupExpiredState, 20L, 20L);
        getLogger().info("ValeEssentials enabled with features: " + enabledFeatures());
    }

    @Override
    public void onDisable() {
        if (poolCountdownTask != null) poolCountdownTask.cancel();
        if (cleanupTask != null) cleanupTask.cancel();
        for (BukkitTask task : new ArrayList<>(pendingTeleports.values())) task.cancel();
        for (TradeSession session : new ArrayList<>(activeTrades)) cancelTrade(session, "<yellow>Trade cancelled because the server is shutting down.");
        for (Player player : Bukkit.getOnlinePlayers()) deliverPendingReturns(player);
        if (store != null) store.save();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        deliverPendingReturns(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        teleportRequests.remove(uuid);
        teleportRequests.values().removeIf(request -> request.requester().equals(uuid));
        leaveRtpPool(event.getPlayer(), false);
        cancelPendingTeleport(event.getPlayer(), false);

        TradeSession session = trades.get(uuid);
        if (session != null) cancelTrade(session, "<yellow>Trade cancelled because a player left.");
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        cancelPendingTeleport(event.getEntity(), true);
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        if (!getConfig().getBoolean("teleport.cancel-on-move", true)) return;
        if (event.getTo() == null || sameBlock(event.getFrom(), event.getTo())) return;
        if (pendingTeleports.containsKey(event.getPlayer().getUniqueId())) {
            cancelPendingTeleport(event.getPlayer(), false);
            send(event.getPlayer(), "<red>Teleport cancelled because you moved.");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof RtpMenu menu) {
            event.setCancelled(true);
            if (!(event.getWhoClicked() instanceof Player player)) return;
            String worldName = menu.worldBySlot().get(event.getRawSlot());
            if (worldName != null) {
                player.closeInventory();
                performRtp(player, worldName);
            } else if (event.getRawSlot() == 22 && getConfig().getBoolean("features.rtp.pool.enabled", true)
                    && player.hasPermission("valeessentials.rtp.pool")) {
                player.closeInventory();
                joinRtpPool(player);
            } else if (event.getRawSlot() == 26) {
                player.closeInventory();
            }
            return;
        }

        if (!(top.getHolder() instanceof TradeHolder holder)) return;
        TradeSession session = holder.session();
        if (!activeTrades.contains(session) || !(event.getWhoClicked() instanceof Player player)) {
            event.setCancelled(true);
            return;
        }

        if (event.getAction() == InventoryAction.COLLECT_TO_CURSOR || event.getClick() == ClickType.DOUBLE_CLICK) {
            event.setCancelled(true);
            return;
        }

        int rawSlot = event.getRawSlot();
        if (rawSlot == 49) {
            event.setCancelled(true);
            cancelTrade(session, "<yellow>Trade cancelled.");
            return;
        }
        if (rawSlot == 20 || rawSlot == 24) {
            event.setCancelled(true);
            if (rawSlot == 20 && session.first().equals(player.getUniqueId())) toggleTradeReady(session, player);
            if (rawSlot == 24 && session.second().equals(player.getUniqueId())) toggleTradeReady(session, player);
            return;
        }

        if (rawSlot < top.getSize()) {
            boolean ownSlot = ownsTradeSlot(session, player.getUniqueId(), rawSlot);
            boolean offerSlot = LEFT_TRADE_SLOTS.contains(rawSlot) || RIGHT_TRADE_SLOTS.contains(rawSlot);
            boolean normalOfferClick = event.getClick() == ClickType.LEFT || event.getClick() == ClickType.RIGHT;
            if (!ownSlot || !offerSlot || !normalOfferClick) {
                event.setCancelled(true);
                return;
            }
            resetTradeReady(session);
            return;
        }

        if (event.isShiftClick()) {
            event.setCancelled(true);
            ItemStack current = event.getCurrentItem();
            Inventory clicked = event.getClickedInventory();
            if (current != null && !current.getType().isAir() && clicked != null) {
                addToOffer(session, player.getUniqueId(), clicked, current, event.getSlot());
            }
        }
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof RtpMenu) {
            event.setCancelled(true);
            return;
        }
        if (!(top.getHolder() instanceof TradeHolder holder)) return;
        TradeSession session = holder.session();
        if (!(event.getWhoClicked() instanceof Player player) || !activeTrades.contains(session)) {
            event.setCancelled(true);
            return;
        }
        for (int rawSlot : event.getRawSlots()) {
            if (rawSlot < top.getSize() && !ownsTradeSlot(session, player.getUniqueId(), rawSlot)) {
                event.setCancelled(true);
                return;
            }
        }
        resetTradeReady(session);
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof TradeHolder holder)) return;
        TradeSession session = holder.session();
        if (!session.completing() && activeTrades.contains(session)) cancelTrade(session, "<yellow>Trade cancelled because the menu was closed.");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        return switch (name) {
            case "valeessentials" -> handleAdmin(sender, args);
            case "tpa", "tpahere" -> handleTeleportRequest(sender, args, name.equals("tpahere"));
            case "tpaccept" -> acceptTeleport(sender);
            case "tpdeny" -> denyTeleport(sender);
            case "trade" -> handleTrade(sender, args);
            case "rtp" -> handleRtp(sender, args);
            case "sethome", "home", "delhome", "homes" -> handleHomes(sender, name, args);
            case "setwarp", "warp", "delwarp", "warps" -> handleWarps(sender, name, args);
            case "spawn", "setspawn" -> handleSpawn(sender, name);
            default -> false;
        };
    }

    private boolean handleAdmin(CommandSender sender, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            send(sender, "<aqua>/tpa <player> <gray>• <aqua>/trade <player> <gray>• <aqua>/rtp <gray>• <aqua>/home <name> <gray>• <aqua>/warp <name> <gray>• <aqua>/spawn");
            if (sender.hasPermission("valeessentials.admin")) send(sender, "<gray>/valeessentials reload | toggle <feature> <on|off>");
            return true;
        }
        if (!sender.hasPermission("valeessentials.admin")) {
            send(sender, "<red>You do not have permission.");
            return true;
        }
        if (args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            validateConfig();
            if (!getConfig().getBoolean("features.rtp.pool.enabled", true)) clearRtpPool();
            if (!getConfig().getBoolean("features.tpa.enabled", true)) teleportRequests.clear();
            send(sender, "<green>ValeEssentials configuration reloaded.");
            return true;
        }
        if (args[0].equalsIgnoreCase("toggle") && args.length >= 3) {
            String feature = args[1].toLowerCase(Locale.ROOT);
            if (!FEATURE_NAMES.contains(feature) || !(args[2].equalsIgnoreCase("on") || args[2].equalsIgnoreCase("off"))) {
                send(sender, "<red>Usage: /valeessentials toggle <tpa|trade|rtp|homes|warps|spawn> <on|off>");
                return true;
            }
            boolean enabled = args[2].equalsIgnoreCase("on");
            getConfig().set(FEATURE_PREFIX + feature + ".enabled", enabled);
            saveConfig();
            send(sender, "<green>Feature <white>" + feature + " <green>is now " + (enabled ? "enabled" : "disabled") + ".");
            if (!enabled && feature.equals("rtp")) clearRtpPool();
            if (!enabled && feature.equals("tpa")) teleportRequests.clear();
            return true;
        }
        send(sender, "<red>Usage: /valeessentials reload | toggle <feature> <on|off>");
        return true;
    }

    private boolean handleTeleportRequest(CommandSender sender, String[] args, boolean here) {
        if (!(sender instanceof Player requester)) {
            send(sender, "<red>This command can only be used by a player.");
            return true;
        }
        if (!feature(requester, "tpa")) return true;
        if (args.length < 1) {
            send(requester, "<red>Usage: /" + (here ? "tpahere" : "tpa") + " <player>");
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null || target.equals(requester)) {
            send(requester, "<red>That player is not online or is invalid.");
            return true;
        }
        long remaining = remainingCooldown(requester, "tpa");
        if (remaining > 0) {
            send(requester, "<yellow>Please wait " + remaining + "s before sending another teleport request.");
            return true;
        }
        long now = System.currentTimeMillis();
        TeleportRequest previous = teleportRequests.put(target.getUniqueId(), new TeleportRequest(requester.getUniqueId(), target.getUniqueId(), here,
                now + getConfig().getLong("features.tpa.request-expiry-seconds", 60) * 1000L));
        if (previous != null && previous.expiresAt() >= now && !previous.requester().equals(requester.getUniqueId())) {
            Player previousRequester = Bukkit.getPlayer(previous.requester());
            if (previousRequester != null) send(previousRequester, "<yellow>Your teleport request was replaced by a newer request.");
        }
        setCooldown(requester, "tpa", getConfig().getLong("features.tpa.request-cooldown-seconds", 10));
        send(requester, "<green>Teleport request sent to <white>" + target.getName() + "<green>.");
        send(target, "<yellow>" + requester.getName() + (here ? " wants you to teleport to them" : " wants to teleport to you")
                + ". <click:run_command:/tpaccept><green>[✔ Accept]</green></click> "
                + "<click:run_command:/tpdeny><red>[✘ Deny]</red></click>");
        return true;
    }

    private boolean acceptTeleport(CommandSender sender) {
        if (!(sender instanceof Player target)) {
            send(sender, "<red>This command can only be used by a player.");
            return true;
        }
        if (!feature(target, "tpa")) return true;
        TeleportRequest request = teleportRequests.remove(target.getUniqueId());
        if (request == null || request.expiresAt() < System.currentTimeMillis()) {
            send(target, "<red>You do not have a pending teleport request.");
            return true;
        }
        Player requester = Bukkit.getPlayer(request.requester());
        if (requester == null) {
            send(target, "<red>The requester is no longer online.");
            return true;
        }
        if (!getConfig().getBoolean("features.tpa.enabled", true) || !requester.hasPermission("valeessentials.use.tpa")) {
            send(target, "<red>That teleport request is no longer valid.");
            return true;
        }
        Player mover = request.here() ? target : requester;
        Location destination = request.here() ? requester.getLocation() : target.getLocation();
        startTeleport(mover, destination, "teleport", getConfig().getLong("teleport.warmup-seconds", 3));
        send(target, "<green>Teleport request accepted.");
        send(requester, "<green>Teleport request accepted.");
        return true;
    }

    private boolean denyTeleport(CommandSender sender) {
        if (!(sender instanceof Player target)) {
            send(sender, "<red>This command can only be used by a player.");
            return true;
        }
        if (!feature(target, "tpa")) return true;
        TeleportRequest request = teleportRequests.remove(target.getUniqueId());
        if (request == null || request.expiresAt() < System.currentTimeMillis()) {
            send(target, "<red>You do not have a pending teleport request.");
            return true;
        }
        Player requester = Bukkit.getPlayer(request.requester());
        send(target, "<yellow>Teleport request denied.");
        if (requester != null) send(requester, "<yellow>" + target.getName() + " denied your teleport request.");
        return true;
    }

    private boolean handleTrade(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            send(sender, "<red>This command can only be used by a player.");
            return true;
        }
        if (!feature(player, "trade")) return true;
        if (args.length == 0) {
            send(player, "<red>Usage: /trade <player> | /trade accept | /trade deny | /trade cancel");
            return true;
        }
        if (args[0].equalsIgnoreCase("cancel")) {
            TradeSession session = trades.get(player.getUniqueId());
            if (session == null) send(player, "<yellow>You are not in a trade.");
            else cancelTrade(session, "<yellow>Trade cancelled.");
            return true;
        }
        if (args[0].equalsIgnoreCase("accept") || args[0].equalsIgnoreCase("deny")) {
            send(player, "<yellow>Trade requests open the trade menu automatically; there is no separate request queue.");
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null || target.equals(player)) {
            send(player, "<red>That player is not online or is invalid.");
            return true;
        }
        if (!target.hasPermission("valeessentials.use.trade")) {
            send(player, "<red>That player cannot use trade.");
            return true;
        }
        if (trades.containsKey(player.getUniqueId()) || trades.containsKey(target.getUniqueId())) {
            send(player, "<red>One of you is already trading.");
            return true;
        }
        openTrade(player, target);
        return true;
    }

    private void openTrade(Player first, Player second) {
        TradeHolder holder = new TradeHolder();
        Inventory inventory = Bukkit.createInventory(holder, 54, Text.component("<dark_purple>Trade: <light_purple>" + first.getName() + " <gray>↔ <light_purple>" + second.getName(), Map.of()));
        TradeSession session = new TradeSession(first.getUniqueId(), second.getUniqueId(), inventory);
        holder.setSession(session);
        activeTrades.add(session);
        trades.put(first.getUniqueId(), session);
        trades.put(second.getUniqueId(), session);
        drawTradeFrame(session);
        first.openInventory(inventory);
        second.openInventory(inventory);
        send(first, "<green>Trade opened. Put items in the left side, then click your ready button.");
        send(second, "<green>Trade opened. Put items in the right side, then click your ready button.");
    }

    private void drawTradeFrame(TradeSession session) {
        Inventory inventory = session.inventory();
        for (int slot = 0; slot < inventory.getSize(); slot++) inventory.setItem(slot, guiItem(Material.BLACK_STAINED_GLASS_PANE, "<dark_gray>"));
        clearSlots(inventory, LEFT_TRADE_SLOTS);
        clearSlots(inventory, RIGHT_TRADE_SLOTS);
        inventory.setItem(4, guiItem(Material.CHEST, "<light_purple>Trade window", List.of(
                "<gray>Top row: first player's offer.",
                "<gray>Bottom row: second player's offer.")));
        inventory.setItem(49, guiItem(Material.BARRIER, "<red>Cancel trade", List.of("<gray>Return all offered items.")));
        inventory.setItem(22, guiItem(Material.PAPER, "<yellow>Both players must ready", List.of("<gray>Items move only after both sides accept.")));
        updateTradeReadyButtons(session);
    }

    private void toggleTradeReady(TradeSession session, Player player) {
        session.setReady(player.getUniqueId(), !session.ready(player.getUniqueId()));
        updateTradeReadyButtons(session);
        if (session.ready(session.first()) && session.ready(session.second())) completeTrade(session);
    }

    private void updateTradeReadyButtons(TradeSession session) {
        session.inventory().setItem(20, readyButton(session.ready(session.first())));
        session.inventory().setItem(24, readyButton(session.ready(session.second())));
    }

    private ItemStack readyButton(boolean ready) {
        return guiItem(ready ? Material.LIME_CONCRETE : Material.GRAY_DYE,
                ready ? "<green>✔ Ready" : "<yellow>Click to ready",
                List.of(ready ? "<gray>Your offer is locked in." : "<gray>Confirm your offer."));
    }

    private void resetTradeReady(TradeSession session) {
        session.setReady(session.first(), false);
        session.setReady(session.second(), false);
        updateTradeReadyButtons(session);
    }

    private void completeTrade(TradeSession session) {
        Player first = Bukkit.getPlayer(session.first());
        Player second = Bukkit.getPlayer(session.second());
        if (first == null || second == null) {
            cancelTrade(session, "<yellow>Trade cancelled because a player left.");
            return;
        }
        List<ItemStack> firstOffer = offeredItems(session.inventory(), LEFT_TRADE_SLOTS);
        List<ItemStack> secondOffer = offeredItems(session.inventory(), RIGHT_TRADE_SLOTS);
        if (!canFit(first.getInventory(), secondOffer) || !canFit(second.getInventory(), firstOffer)) {
            resetTradeReady(session);
            send(first, "<red>Trade cancelled: one inventory cannot fit the offered items.");
            send(second, "<red>Trade cancelled: one inventory cannot fit the offered items.");
            return;
        }
        session.setCompleting(true);
        clearSlots(session.inventory(), LEFT_TRADE_SLOTS);
        clearSlots(session.inventory(), RIGHT_TRADE_SLOTS);
        giveOrDrop(first, secondOffer);
        giveOrDrop(second, firstOffer);
        activeTrades.remove(session);
        trades.remove(session.first());
        trades.remove(session.second());
        first.closeInventory();
        second.closeInventory();
        send(first, "<green>Trade completed.");
        send(second, "<green>Trade completed.");
    }

    private void addToOffer(TradeSession session, UUID playerId, Inventory sourceInventory, ItemStack source, int sourceSlot) {
        List<Integer> slots = session.first().equals(playerId) ? LEFT_TRADE_SLOTS : RIGHT_TRADE_SLOTS;
        int remaining = source.getAmount();
        for (int slot : slots) {
            ItemStack existing = session.inventory().getItem(slot);
            if (existing == null || existing.getType().isAir() || !existing.isSimilar(source) || existing.getAmount() >= existing.getMaxStackSize()) continue;
            int amount = Math.min(remaining, existing.getMaxStackSize() - existing.getAmount());
            existing.setAmount(existing.getAmount() + amount);
            remaining -= amount;
            if (remaining == 0) break;
        }
        if (remaining > 0) {
            for (int slot : slots) {
                ItemStack existing = session.inventory().getItem(slot);
                if (existing != null && !existing.getType().isAir()) continue;
                int amount = Math.min(remaining, source.getMaxStackSize());
                ItemStack offered = source.clone();
                offered.setAmount(amount);
                session.inventory().setItem(slot, offered);
                remaining -= amount;
                if (remaining == 0) break;
            }
        }
        int moved = source.getAmount() - remaining;
        if (moved > 0) {
            source.setAmount(source.getAmount() - moved);
            sourceInventory.setItem(sourceSlot, source.getAmount() == 0 ? null : source);
            resetTradeReady(session);
        }
    }

    private void cancelTrade(TradeSession session, String message) {
        if (!activeTrades.remove(session)) return;
        session.setCompleting(true);
        Player first = Bukkit.getPlayer(session.first());
        Player second = Bukkit.getPlayer(session.second());
        returnOffers(session, session.first(), LEFT_TRADE_SLOTS, first);
        returnOffers(session, session.second(), RIGHT_TRADE_SLOTS, second);
        trades.remove(session.first());
        trades.remove(session.second());
        if (first != null && first.isOnline()) {
            if (first.getOpenInventory().getTopInventory().equals(session.inventory())) first.closeInventory();
            send(first, message);
        }
        if (second != null && second.isOnline()) {
            if (second.getOpenInventory().getTopInventory().equals(session.inventory())) second.closeInventory();
            send(second, message);
        }
    }

    private void returnOffers(TradeSession session, UUID ownerId, List<Integer> slots, Player owner) {
        List<ItemStack> items = offeredItems(session.inventory(), slots);
        clearSlots(session.inventory(), slots);
        if (owner != null && owner.isOnline()) giveOrDrop(owner, items);
        else if (!items.isEmpty()) queueReturns(ownerId, items);
    }

    private boolean handleRtp(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            send(sender, "<red>This command can only be used by a player.");
            return true;
        }
        if (!feature(player, "rtp")) return true;
        if (args.length > 0) {
            if (!args[0].equalsIgnoreCase("pool") || args.length > 2) {
                send(player, "<red>Usage: /rtp [pool|pool leave|pool status]");
                return true;
            }
            if (args.length == 2 && args[1].equalsIgnoreCase("leave")) leaveRtpPool(player, true);
            else if (args.length == 2 && args[1].equalsIgnoreCase("status")) sendPoolStatus(player);
            else if (args.length == 1) joinRtpPool(player);
            else send(player, "<red>Usage: /rtp [pool|pool leave|pool status]");
            return true;
        }
        openRtpMenu(player);
        return true;
    }

    private void openRtpMenu(Player player) {
        RtpMenu holder = new RtpMenu();
        Inventory inventory = Bukkit.createInventory(holder, 27, Text.component(getConfig().getString("features.rtp.gui-title", "<dark_aqua>Random Teleport"), Map.of()));
        holder.setInventory(inventory);
        fillInventory(inventory, guiItem(Material.BLACK_STAINED_GLASS_PANE, "<dark_gray>"));
        List<String> worlds = getConfiguredRtpWorlds(player);
        int[] slots = {10, 12, 14, 16, 19, 21, 23, 25};
        for (int i = 0; i < worlds.size() && i < slots.length; i++) {
            String worldName = worlds.get(i);
            World world = Bukkit.getWorld(worldName);
            if (world == null) continue;
            holder.worldBySlot().put(slots[i], worldName);
            inventory.setItem(slots[i], guiItem(rtpIcon(world), "<aqua>" + rtpWorldLabel(world), List.of(
                    "<gray>Randomly teleport in this dimension.",
                    "<dark_gray>World: " + worldName,
                    "<dark_gray>Radius: " + getConfig().getInt("features.rtp.world-settings." + worldName + ".min-radius", 100) + "-" + getConfig().getInt("features.rtp.world-settings." + worldName + ".max-radius", 5000))));
        }
        if (worlds.isEmpty()) {
            inventory.setItem(13, guiItem(Material.BARRIER, "<red>No RTP dimensions enabled", List.of("<gray>Enable a dimension in config.yml.")));
        }
        inventory.setItem(4, guiItem(Material.COMPASS, "<aqua>Choose a dimension", List.of("<gray>Safe locations are selected automatically.")));
        if (getConfig().getBoolean("features.rtp.pool.enabled", true) && player.hasPermission("valeessentials.rtp.pool")) {
            inventory.setItem(22, guiItem(Material.ENDER_EYE, "<light_purple>RTP pool", List.of(
                    "<gray>Join a group teleport.",
                    "<white>" + rtpPool.size() + " <gray>player(s) waiting")));
        }
        inventory.setItem(26, guiItem(Material.BARRIER, "<red>Close"));
        player.openInventory(inventory);
    }

    private void joinRtpPool(Player player) {
        if (!feature(player, "rtp")) return;
        if (!getConfig().getBoolean("features.rtp.pool.enabled", true) || !player.hasPermission("valeessentials.rtp.pool")) {
            send(player, "<red>The RTP pool is disabled.");
            return;
        }
        if (rtpPool.contains(player.getUniqueId())) {
            send(player, "<yellow>You are already in the RTP pool. Use /rtp pool leave to leave it.");
            return;
        }
        long remaining = remainingCooldown(player, "rtp");
        if (remaining > 0) {
            send(player, "<yellow>Please wait " + remaining + "s before joining the RTP pool.");
            return;
        }
        int max = Math.max(1, getConfig().getInt("features.rtp.pool.max-players", 8));
        if (rtpPool.size() >= max) {
            send(player, "<red>The RTP pool is full.");
            return;
        }
        rtpPool.add(player.getUniqueId());
        send(player, "<green>You joined the RTP pool. <gray>(" + rtpPool.size() + "/" + max + ")");
        int min = Math.max(1, Math.min(max, getConfig().getInt("features.rtp.pool.min-players", 2)));
        if (rtpPool.size() >= min && poolCountdownTask == null) startPoolCountdown();
        if (rtpPool.size() >= max && poolCountdownTask != null) executeRtpPool();
    }

    private void leaveRtpPool(Player player, boolean notify) {
        if (!rtpPool.remove(player.getUniqueId())) {
            if (notify) send(player, "<yellow>You are not in the RTP pool.");
            return;
        }
        if (notify) send(player, "<yellow>You left the RTP pool.");
        int min = Math.max(1, getConfig().getInt("features.rtp.pool.min-players", 2));
        if (rtpPool.size() < min && poolCountdownTask != null) {
            poolCountdownTask.cancel();
            poolCountdownTask = null;
            broadcastPool("<yellow>RTP pool countdown cancelled because there are not enough players.");
        }
    }

    private void startPoolCountdown() {
        int countdown = Math.max(1, getConfig().getInt("features.rtp.pool.countdown-seconds", 10));
        final int[] remaining = {countdown};
        broadcastPool("<light_purple>RTP pool found enough players. Teleporting in <white>" + remaining[0] + "s<light_purple>.");
        poolCountdownTask = Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (rtpPool.size() < Math.max(1, getConfig().getInt("features.rtp.pool.min-players", 2))) {
                poolCountdownTask.cancel();
                poolCountdownTask = null;
                return;
            }
            remaining[0]--;
            if (remaining[0] <= 0) executeRtpPool();
            else if (remaining[0] <= 5 || remaining[0] % 5 == 0) broadcastPool("<light_purple>RTP pool teleporting in <white>" + remaining[0] + "s<light_purple>.");
        }, 20L, 20L);
    }

    private void executeRtpPool() {
        if (poolCountdownTask != null) poolCountdownTask.cancel();
        poolCountdownTask = null;
        List<Player> players = new ArrayList<>();
        int max = Math.max(1, getConfig().getInt("features.rtp.pool.max-players", 8));
        for (UUID uuid : new ArrayList<>(rtpPool)) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline() && players.size() < max) players.add(player);
        }
        rtpPool.clear();
        if (players.size() < Math.max(1, getConfig().getInt("features.rtp.pool.min-players", 2))) {
            for (Player player : players) send(player, "<yellow>RTP pool cancelled because there are not enough online players.");
            return;
        }
        String worldName = getConfig().getString("features.rtp.pool.world", "world");
        World world = Bukkit.getWorld(worldName);
        if (world == null) world = players.get(0).getWorld();
        if (!isRtpWorldEnabled(world)) {
            for (Player player : players) send(player, "<red>RTP is disabled for the pool's dimension.");
            return;
        }
        Location anchor = findRtpLocation(world, "features.rtp.world-settings." + world.getName());
        if (anchor == null) {
            for (Player player : players) send(player, "<red>The RTP pool could not find a safe destination.");
            return;
        }
        int spread = Math.max(0, getConfig().getInt("features.rtp.pool.spread-radius", 10));
        for (Player player : players) {
            Location destination = findNearbySafeLocation(anchor, spread);
            startTeleport(player, destination == null ? anchor : destination, "RTP pool", getConfig().getLong("features.rtp.pool.warmup-seconds", 3));
            setCooldown(player, "rtp", getConfig().getLong("features.rtp.pool.cooldown-seconds", 60));
        }
        for (Player player : players) send(player, "<light_purple>RTP pool launched <white>" + players.size() + " <light_purple>players.");
    }

    private void clearRtpPool() {
        if (poolCountdownTask != null) poolCountdownTask.cancel();
        poolCountdownTask = null;
        for (UUID uuid : rtpPool) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) send(player, "<yellow>RTP pool disabled; you were removed from the queue.");
        }
        rtpPool.clear();
    }

    private void sendPoolStatus(Player player) {
        send(player, "<light_purple>RTP pool: <white>" + rtpPool.size() + "/" + getConfig().getInt("features.rtp.pool.max-players", 8) + " <gray>waiting.");
    }

    private void broadcastPool(String message) {
        for (UUID uuid : rtpPool) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) send(player, message);
        }
    }

    private void performRtp(Player player, String worldName) {
        if (!feature(player, "rtp")) return;
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            send(player, "<red>That RTP world is not available.");
            return;
        }
        if (!isRtpWorldEnabled(world)) {
            send(player, "<red>RTP is disabled for that dimension.");
            return;
        }
        long remaining = remainingCooldown(player, "rtp");
        if (remaining > 0) {
            send(player, "<yellow>Please wait " + remaining + "s before using RTP again.");
            return;
        }
        Location location = findRtpLocation(world, "features.rtp.world-settings." + worldName);
        if (location == null) {
            send(player, "<red>No safe RTP location was found. Try again in a moment.");
            return;
        }
        setCooldown(player, "rtp", getConfig().getLong("features.rtp.cooldown-seconds", 60));
        startTeleport(player, location, "RTP", getConfig().getLong("features.rtp.warmup-seconds", 3));
    }

    private Location findRtpLocation(World world, String path) {
        int minRadius = Math.max(0, getConfig().getInt(path + ".min-radius", 100));
        int maxRadius = Math.max(minRadius + 1, getConfig().getInt(path + ".max-radius", 5000));
        int attempts = Math.min(16, Math.max(1, getConfig().getInt(path + ".attempts", 16)));
        int centerX = getConfig().getInt(path + ".center-x", world.getSpawnLocation().getBlockX());
        int centerZ = getConfig().getInt(path + ".center-z", world.getSpawnLocation().getBlockZ());
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int attempt = 0; attempt < attempts; attempt++) {
            double angle = random.nextDouble(0, Math.PI * 2);
            int radius = random.nextInt(minRadius, maxRadius + 1);
            int x = centerX + (int) Math.round(Math.cos(angle) * radius);
            int z = centerZ + (int) Math.round(Math.sin(angle) * radius);
            Block ground = world.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            if (ground.getY() < world.getMinHeight() || ground.getY() + 2 >= world.getMaxHeight()) continue;
            Block feet = ground.getRelative(BlockFace.UP);
            Block head = feet.getRelative(BlockFace.UP);
            if (!isSafeGround(ground) || !feet.isPassable() || !head.isPassable()) continue;
            return new Location(world, x + 0.5, ground.getY() + 1.0, z + 0.5);
        }
        return null;
    }

    private Location findNearbySafeLocation(Location anchor, int spread) {
        if (spread <= 0) return anchor;
        World world = anchor.getWorld();
        for (int i = 0; i < 8; i++) {
            int x = anchor.getBlockX() + ThreadLocalRandom.current().nextInt(-spread, spread + 1);
            int z = anchor.getBlockZ() + ThreadLocalRandom.current().nextInt(-spread, spread + 1);
            Block ground = world.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
            if (isSafeGround(ground) && ground.getRelative(BlockFace.UP).isPassable() && ground.getRelative(BlockFace.UP, 2).isPassable()) return new Location(world, x + 0.5, ground.getY() + 1, z + 0.5);
        }
        return null;
    }

    private boolean isSafeGround(Block ground) {
        Material type = ground.getType();
        return type.isSolid() && !isDangerous(type) && !isDangerous(ground.getRelative(BlockFace.UP).getType());
    }

    private boolean isDangerous(Material material) {
        return material == Material.LAVA || material == Material.WATER || material == Material.FIRE || material == Material.SOUL_FIRE
                || material == Material.CACTUS || material == Material.MAGMA_BLOCK || material == Material.CAMPFIRE
                || material == Material.SOUL_CAMPFIRE || material == Material.POWDER_SNOW;
    }

    private void startTeleport(Player player, Location destination, String reason, long warmupSeconds) {
        cancelPendingTeleport(player, false);
        Location destinationCopy = destination.clone();
        long ticks = Math.max(0L, warmupSeconds) * 20L;
        if (ticks == 0) {
            finishTeleport(player, destinationCopy);
            return;
        }
        send(player, "<green>" + reason + " in <white>" + warmupSeconds + "s<green>. Do not move.");
        pendingTeleports.put(player.getUniqueId(), Bukkit.getScheduler().runTaskLater(this, () -> {
            pendingTeleports.remove(player.getUniqueId());
            finishTeleport(player, destinationCopy);
        }, ticks));
    }

    private void finishTeleport(Player player, Location destination) {
        if (!player.isOnline()) return;
        if (destination.getWorld() == null || !player.teleport(destination)) {
            send(player, "<red>Teleport failed. The destination is no longer available.");
            return;
        }
        send(player, "<green>Teleported.");
    }

    private void cancelPendingTeleport(Player player, boolean notify) {
        BukkitTask task = pendingTeleports.remove(player.getUniqueId());
        if (task != null) task.cancel();
        if (notify && task != null) send(player, "<yellow>Teleport cancelled.");
    }

    private boolean handleHomes(CommandSender sender, String command, String[] args) {
        if (!(sender instanceof Player player)) {
            send(sender, "<red>This command can only be used by a player.");
            return true;
        }
        if (!feature(player, "homes")) return true;
        String name = args.length > 0 ? normalizeName(args[0]) : "home";
        if (command.equals("homes")) {
            ConfigurationSection section = store.data().getConfigurationSection("homes." + player.getUniqueId());
            List<String> names = section == null ? List.of() : new ArrayList<>(section.getKeys(false));
            send(player, names.isEmpty() ? "<yellow>You have no homes." : "<green>Your homes: <white>" + String.join("<gray>, <white>", names));
            return true;
        }
        if (!validName(name)) {
            send(player, "<red>Names may contain only letters, numbers, _ and - (1-24 characters).");
            return true;
        }
        String path = "homes." + player.getUniqueId() + "." + name;
        if (command.equals("sethome")) {
            if (!store.data().contains(path) && homeCount(player) >= Math.max(1, getConfig().getInt("features.homes.max-per-player", 3))) {
                send(player, "<red>You have reached your home limit.");
                return true;
            }
            saveLocation(path, player.getLocation());
            send(player, "<green>Home <white>" + name + " <green>set.");
        } else if (command.equals("delhome")) {
            if (!store.data().contains(path)) send(player, "<red>That home does not exist.");
            else {
                store.data().set(path, null);
                store.save();
                send(player, "<green>Home <white>" + name + " <green>deleted.");
            }
        } else {
            Location location = loadLocation(path);
            if (location == null) send(player, "<red>That home does not exist or its world is unavailable.");
            else startTeleport(player, location, "Home", getConfig().getLong("teleport.warmup-seconds", 3));
        }
        return true;
    }

    private boolean handleWarps(CommandSender sender, String command, String[] args) {
        if (!feature(sender, "warps")) return true;
        String name = args.length > 0 ? normalizeName(args[0]) : "";
        if (command.equals("warps")) {
            ConfigurationSection section = store.data().getConfigurationSection("warps");
            List<String> names = section == null ? List.of() : new ArrayList<>(section.getKeys(false));
            send(sender, names.isEmpty() ? "<yellow>No public warps are configured." : "<green>Public warps: <white>" + String.join("<gray>, <white>", names));
            return true;
        }
        if (!validName(name)) {
            send(sender, "<red>Usage: /" + command + " <name>");
            return true;
        }
        String path = "warps." + name;
        if (command.equals("setwarp")) {
            if (!sender.hasPermission("valeessentials.admin.warps")) {
                send(sender, "<red>You do not have permission.");
                return true;
            }
            if (!(sender instanceof Player player)) {
                send(sender, "<red>Only a player can set a warp location.");
                return true;
            }
            saveLocation(path, player.getLocation());
            send(sender, "<green>Warp <white>" + name + " <green>set.");
        } else if (command.equals("delwarp")) {
            if (!sender.hasPermission("valeessentials.admin.warps")) {
                send(sender, "<red>You do not have permission.");
                return true;
            }
            store.data().set(path, null);
            store.save();
            send(sender, "<green>Warp <white>" + name + " <green>deleted.");
        } else {
            if (!(sender instanceof Player player)) {
                send(sender, "<red>This command can only be used by a player.");
                return true;
            }
            Location location = loadLocation(path);
            if (location == null) send(player, "<red>That warp does not exist or its world is unavailable.");
            else startTeleport(player, location, "Warp", getConfig().getLong("teleport.warmup-seconds", 3));
        }
        return true;
    }

    private boolean handleSpawn(CommandSender sender, String command) {
        if (!feature(sender, "spawn")) return true;
        if (command.equals("setspawn")) {
            if (!sender.hasPermission("valeessentials.admin.spawn")) {
                send(sender, "<red>You do not have permission.");
                return true;
            }
            if (!(sender instanceof Player player)) {
                send(sender, "<red>Only a player can set the spawn location.");
                return true;
            }
            saveLocation("spawn", player.getLocation());
            send(player, "<green>Server spawn set.");
            return true;
        }
        if (!(sender instanceof Player player)) {
            send(sender, "<red>This command can only be used by a player.");
            return true;
        }
        Location location = loadLocation("spawn");
        if (location == null) location = player.getWorld().getSpawnLocation();
        startTeleport(player, location, "Spawn", getConfig().getLong("features.spawn.warmup-seconds", 3));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("valeessentials")) {
            if (args.length == 1) return partial(args[0], List.of("help", "reload", "toggle"));
            if (args.length == 2 && args[0].equalsIgnoreCase("toggle")) return partial(args[1], FEATURE_NAMES);
            if (args.length == 3 && args[0].equalsIgnoreCase("toggle")) return partial(args[2], List.of("on", "off"));
        }
        if (name.equals("rtp") && args.length == 1) return partial(args[0], List.of("pool"));
        if (name.equals("rtp") && args.length == 2 && args[0].equalsIgnoreCase("pool")) return partial(args[1], List.of("leave", "status"));
        if (name.equals("trade") && args.length == 1) return onlineNames(args[0], sender);
        if ((name.equals("tpa") || name.equals("tpahere")) && args.length == 1) return onlineNames(args[0], sender);
        if (List.of("home", "sethome", "delhome").contains(name) && args.length == 1 && sender instanceof Player player) return partial(args[0], homeNames(player));
        if (List.of("warp", "delwarp").contains(name) && args.length == 1) return partial(args[0], warpNames());
        return List.of();
    }

    private void cleanupExpiredState() {
        long now = System.currentTimeMillis();
        teleportRequests.values().removeIf(request -> request.expiresAt() < now || Bukkit.getPlayer(request.requester()) == null || Bukkit.getPlayer(request.target()) == null);
        cooldowns.entrySet().removeIf(entry -> entry.getValue() < now);
    }

    private boolean feature(CommandSender sender, String feature) {
        if (!getConfig().getBoolean(FEATURE_PREFIX + feature + ".enabled", true)) {
            send(sender, "<red>That feature is currently disabled.");
            return false;
        }
        if (sender instanceof Player player && !player.hasPermission("valeessentials.use." + feature)) {
            send(player, "<red>You do not have permission to use that feature.");
            return false;
        }
        return true;
    }

    private void validateConfig() {
        boolean changed = false;
        String defaultWorld = Bukkit.getWorlds().isEmpty() ? "world" : Bukkit.getWorlds().get(0).getName();

        changed |= clampLong("features.tpa.request-expiry-seconds", 60, 1);
        changed |= clampLong("features.tpa.request-cooldown-seconds", 10, 0);
        changed |= clampLong("features.rtp.cooldown-seconds", 60, 0);
        changed |= clampLong("features.rtp.warmup-seconds", 2, 0);
        changed |= clampLong("features.rtp.pool.countdown-seconds", 10, 1);
        changed |= clampLong("features.rtp.pool.warmup-seconds", 2, 0);
        changed |= clampLong("features.rtp.pool.cooldown-seconds", 60, 0);
        changed |= clampLong("teleport.warmup-seconds", 2, 0);
        changed |= clampLong("features.spawn.warmup-seconds", 3, 0);

        List<String> rtpWorlds = getConfig().getStringList("features.rtp.worlds");
        if (rtpWorlds.isEmpty()) {
            getConfig().set("features.rtp.worlds", List.of(defaultWorld));
            rtpWorlds = List.of(defaultWorld);
            changed = true;
        }
        if (!getConfig().contains("features.rtp.dimensions")) {
            LinkedHashSet<String> migratedWorlds = new LinkedHashSet<>(rtpWorlds);
            for (World world : Bukkit.getWorlds()) {
                if (world.getEnvironment() == World.Environment.NETHER || world.getEnvironment() == World.Environment.THE_END) {
                    migratedWorlds.add(world.getName());
                }
            }
            getConfig().set("features.rtp.worlds", new ArrayList<>(migratedWorlds));
            getConfig().set("features.rtp.dimensions.overworld", true);
            getConfig().set("features.rtp.dimensions.nether", false);
            getConfig().set("features.rtp.dimensions.end", false);
            rtpWorlds = new ArrayList<>(migratedWorlds);
            changed = true;
        }
        String poolWorld = getConfig().getString("features.rtp.pool.world", defaultWorld);
        if (poolWorld == null || poolWorld.isBlank()) {
            getConfig().set("features.rtp.pool.world", defaultWorld);
            poolWorld = defaultWorld;
            changed = true;
        }

        int minimumPlayers = Math.max(1, getConfig().getInt("features.rtp.pool.min-players", 2));
        int maximumPlayers = Math.max(minimumPlayers, getConfig().getInt("features.rtp.pool.max-players", 8));
        if (getConfig().getInt("features.rtp.pool.min-players", 2) != minimumPlayers) {
            getConfig().set("features.rtp.pool.min-players", minimumPlayers);
            changed = true;
        }
        if (getConfig().getInt("features.rtp.pool.max-players", 8) != maximumPlayers) {
            getConfig().set("features.rtp.pool.max-players", maximumPlayers);
            changed = true;
        }

        for (String worldName : rtpWorlds) {
            String worldPath = "features.rtp.world-settings." + worldName;
            int minimumRadius = Math.max(0, getConfig().getInt(worldPath + ".min-radius", 100));
            int maximumRadius = Math.max(minimumRadius + 1, getConfig().getInt(worldPath + ".max-radius", 5000));
            if (getConfig().getInt(worldPath + ".min-radius", 100) != minimumRadius) {
                getConfig().set(worldPath + ".min-radius", minimumRadius);
                changed = true;
            }
            if (getConfig().getInt(worldPath + ".max-radius", 5000) != maximumRadius) {
                getConfig().set(worldPath + ".max-radius", maximumRadius);
                changed = true;
            }
            int attempts = Math.min(16, Math.max(1, getConfig().getInt(worldPath + ".attempts", 16)));
            if (getConfig().getInt(worldPath + ".attempts", 16) != attempts) {
                getConfig().set(worldPath + ".attempts", attempts);
                changed = true;
            }
        }

        int homeLimit = Math.max(1, getConfig().getInt("features.homes.max-per-player", 3));
        if (getConfig().getInt("features.homes.max-per-player", 3) != homeLimit) {
            getConfig().set("features.homes.max-per-player", homeLimit);
            changed = true;
        }

        for (String worldName : rtpWorlds) {
            if (Bukkit.getWorld(worldName) == null) getLogger().warning("Configured RTP world is not loaded: " + worldName);
        }
        if (Bukkit.getWorld(poolWorld) == null) getLogger().warning("Configured RTP pool world is not loaded: " + poolWorld);
        if (changed) {
            saveConfig();
            getLogger().info("Invalid ValeEssentials configuration values were corrected and saved.");
        }
    }

    private boolean clampLong(String path, long fallback, long minimum) {
        long configured = getConfig().getLong(path, fallback);
        long corrected = Math.max(minimum, configured);
        if (configured == corrected) return false;
        getConfig().set(path, corrected);
        return true;
    }

    private List<String> enabledFeatures() {
        return FEATURE_NAMES.stream().filter(feature -> getConfig().getBoolean(FEATURE_PREFIX + feature + ".enabled", true)).toList();
    }

    private void saveLocation(String path, Location location) {
        store.data().set(path + ".world", location.getWorld().getName());
        store.data().set(path + ".x", location.getX());
        store.data().set(path + ".y", location.getY());
        store.data().set(path + ".z", location.getZ());
        store.data().set(path + ".yaw", (double) location.getYaw());
        store.data().set(path + ".pitch", (double) location.getPitch());
        store.save();
    }

    private Location loadLocation(String path) {
        String worldName = store.data().getString(path + ".world");
        World world = worldName == null ? null : Bukkit.getWorld(worldName);
        if (world == null || !store.data().contains(path + ".x")) return null;
        return new Location(world, store.data().getDouble(path + ".x"), store.data().getDouble(path + ".y"), store.data().getDouble(path + ".z"),
                (float) store.data().getDouble(path + ".yaw"), (float) store.data().getDouble(path + ".pitch"));
    }

    private int homeCount(Player player) {
        ConfigurationSection section = store.data().getConfigurationSection("homes." + player.getUniqueId());
        return section == null ? 0 : section.getKeys(false).size();
    }

    private boolean validName(String name) {
        return name != null && name.matches("[A-Za-z0-9_-]{1,24}");
    }

    private String normalizeName(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }

    private void deliverPendingReturns(Player player) {
        List<ItemStack> items = new ArrayList<>();
        List<?> stored = store.data().getList("pending-returns." + player.getUniqueId(), List.of());
        for (Object value : stored) if (value instanceof ItemStack item) items.add(item);
        if (items.isEmpty()) return;
        store.data().set("pending-returns." + player.getUniqueId(), null);
        store.save();
        giveOrDrop(player, items);
        send(player, "<yellow>Your cancelled trade items have been returned.");
    }

    private void queueReturns(UUID uuid, List<ItemStack> items) {
        List<ItemStack> stored = new ArrayList<>();
        List<?> old = store.data().getList("pending-returns." + uuid, List.of());
        for (Object value : old) if (value instanceof ItemStack item) stored.add(item);
        stored.addAll(cloneItems(items));
        store.data().set("pending-returns." + uuid, stored);
        store.save();
    }

    private void giveOrDrop(Player player, List<ItemStack> items) {
        for (ItemStack item : items) {
            if (item == null || item.getType().isAir()) continue;
            Map<Integer, ItemStack> leftovers = player.getInventory().addItem(item.clone());
            for (ItemStack leftover : leftovers.values()) player.getWorld().dropItemNaturally(player.getLocation(), leftover);
        }
    }

    private boolean canFit(Inventory inventory, List<ItemStack> incoming) {
        List<ItemStack> simulated = new ArrayList<>();
        for (ItemStack item : inventory.getStorageContents()) simulated.add(item == null ? null : item.clone());
        for (ItemStack incomingItem : incoming) {
            int remaining = incomingItem.getAmount();
            for (ItemStack existing : simulated) {
                if (existing == null || !existing.isSimilar(incomingItem) || existing.getAmount() >= existing.getMaxStackSize()) continue;
                int amount = Math.min(remaining, existing.getMaxStackSize() - existing.getAmount());
                existing.setAmount(existing.getAmount() + amount);
                remaining -= amount;
                if (remaining == 0) break;
            }
            while (remaining > 0) {
                int empty = -1;
                for (int index = 0; index < simulated.size(); index++) if (simulated.get(index) == null || simulated.get(index).getType().isAir()) { empty = index; break; }
                if (empty < 0) return false;
                ItemStack placed = incomingItem.clone();
                placed.setAmount(Math.min(remaining, placed.getMaxStackSize()));
                simulated.set(empty, placed);
                remaining -= placed.getAmount();
            }
        }
        return true;
    }

    private List<ItemStack> offeredItems(Inventory inventory, List<Integer> slots) {
        List<ItemStack> result = new ArrayList<>();
        for (int slot : slots) {
            ItemStack item = inventory.getItem(slot);
            if (item != null && !item.getType().isAir()) result.add(item.clone());
        }
        return result;
    }

    private void clearSlots(Inventory inventory, List<Integer> slots) {
        for (int slot : slots) inventory.setItem(slot, null);
    }

    private boolean ownsTradeSlot(TradeSession session, UUID player, int slot) {
        return (session.first().equals(player) && LEFT_TRADE_SLOTS.contains(slot)) || (session.second().equals(player) && RIGHT_TRADE_SLOTS.contains(slot));
    }

    private long remainingCooldown(Player player, String key) {
        return Math.max(0L, (cooldowns.getOrDefault(player.getUniqueId() + key, 0L) - System.currentTimeMillis() + 999L) / 1000L);
    }

    private void setCooldown(Player player, String key, long seconds) {
        cooldowns.put(player.getUniqueId() + key, System.currentTimeMillis() + Math.max(0L, seconds) * 1000L);
    }

    private ItemStack guiItem(Material material, String name, String... lore) {
        return guiItem(material, name, List.of(lore));
    }

    private ItemStack guiItem(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Text.component(name, Map.of()));
        if (!lore.isEmpty()) meta.lore(lore.stream().map(line -> Text.component(line, Map.of())).toList());
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        item.setItemMeta(meta);
        return item;
    }

    private void fillInventory(Inventory inventory, ItemStack filler) {
        for (int slot = 0; slot < inventory.getSize(); slot++) inventory.setItem(slot, filler.clone());
    }

    private Material rtpIcon(World world) {
        return switch (world.getEnvironment()) {
            case NETHER -> Material.NETHERRACK;
            case THE_END -> Material.END_STONE;
            default -> Material.GRASS_BLOCK;
        };
    }

    private String rtpWorldLabel(World world) {
        return switch (world.getEnvironment()) {
            case NETHER -> "Nether";
            case THE_END -> "The End";
            default -> "Overworld";
        };
    }

    private boolean isRtpWorldEnabled(World world) {
        return switch (world.getEnvironment()) {
            case NETHER -> getConfig().getBoolean("features.rtp.dimensions.nether", false);
            case THE_END -> getConfig().getBoolean("features.rtp.dimensions.end", false);
            default -> getConfig().getBoolean("features.rtp.dimensions.overworld", true);
        };
    }

    private void send(CommandSender sender, String message) {
        Text.send(sender, message, Map.of());
    }

    private boolean sameBlock(Location first, Location second) {
        return first.getWorld() == second.getWorld() && first.getBlockX() == second.getBlockX() && first.getBlockY() == second.getBlockY() && first.getBlockZ() == second.getBlockZ();
    }

    private List<String> getConfiguredRtpWorlds(Player player) {
        List<String> configured = getConfig().getStringList("features.rtp.worlds");
        if (configured.isEmpty()) configured = Bukkit.getWorlds().stream().map(World::getName).toList();
        List<String> available = configured.stream()
                .map(Bukkit::getWorld)
                .filter(Objects::nonNull)
                .filter(this::isRtpWorldEnabled)
                .map(World::getName)
                .distinct()
                .toList();
        return available.isEmpty() && isRtpWorldEnabled(player.getWorld()) ? List.of(player.getWorld().getName()) : available;
    }

    private List<String> homeNames(Player player) {
        ConfigurationSection section = store.data().getConfigurationSection("homes." + player.getUniqueId());
        return section == null ? List.of() : new ArrayList<>(section.getKeys(false));
    }

    private List<String> warpNames() {
        ConfigurationSection section = store.data().getConfigurationSection("warps");
        return section == null ? List.of() : new ArrayList<>(section.getKeys(false));
    }

    private List<String> onlineNames(String prefix, CommandSender sender) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return Bukkit.getOnlinePlayers().stream().filter(player -> !player.equals(sender)).map(Player::getName).filter(name -> name.toLowerCase(Locale.ROOT).startsWith(lower)).sorted().toList();
    }

    private List<String> partial(String prefix, Collection<String> values) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(lower)).sorted().toList();
    }

    private List<ItemStack> cloneItems(List<ItemStack> items) {
        return items.stream().filter(Objects::nonNull).map(ItemStack::clone).toList();
    }

    private static final class RtpMenu implements InventoryHolder {
        private Inventory inventory;
        private final Map<Integer, String> worldBySlot = new HashMap<>();

        @Override public Inventory getInventory() { return inventory; }
        private void setInventory(Inventory inventory) { this.inventory = inventory; }
        private Map<Integer, String> worldBySlot() { return worldBySlot; }
    }

    private static final class TradeHolder implements InventoryHolder {
        private TradeSession session;
        @Override public Inventory getInventory() { return session == null ? null : session.inventory(); }
        private void setSession(TradeSession session) { this.session = session; }
        private TradeSession session() { return session; }
    }

    private static final class TradeSession {
        private final UUID first;
        private final UUID second;
        private final Inventory inventory;
        private final Map<UUID, Boolean> ready = new HashMap<>();
        private boolean completing;

        private TradeSession(UUID first, UUID second, Inventory inventory) {
            this.first = first;
            this.second = second;
            this.inventory = inventory;
            ready.put(first, false);
            ready.put(second, false);
        }

        private UUID first() { return first; }
        private UUID second() { return second; }
        private Inventory inventory() { return inventory; }
        private boolean ready(UUID uuid) { return ready.getOrDefault(uuid, false); }
        private void setReady(UUID uuid, boolean value) { ready.put(uuid, value); }
        private boolean completing() { return completing; }
        private void setCompleting(boolean completing) { this.completing = completing; }
    }

    private record TeleportRequest(UUID requester, UUID target, boolean here, long expiresAt) { }
}
