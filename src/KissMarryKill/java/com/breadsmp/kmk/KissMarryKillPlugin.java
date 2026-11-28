package com.breadsmp.kmk;

import com.breadsmp.common.YamlStore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.util.BoundingBox;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.AbstractSkeleton;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.ExplosionPrimeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class KissMarryKillPlugin extends JavaPlugin implements Listener, TabExecutor {
    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final int[] PROMPT_SLOTS = {10, 19, 28};
    private static final int[][] CHOICE_SLOTS = {{12, 13, 14}, {21, 22, 23}, {30, 31, 32}};
    private static final Decision[] DECISIONS = Decision.values();

    private final Map<String, PromptDefinition> prompts = new LinkedHashMap<>();
    private final Map<String, List<PromptDefinition>> pools = new LinkedHashMap<>();
    private final Map<UUID, RoundSession> sessions = new HashMap<>();
    private final Map<UUID, UUID> liveCompanions = new HashMap<>();
    private final Map<UUID, UUID> companionTargets = new HashMap<>();
    private final Map<UUID, BossTrack> liveBosses = new HashMap<>();

    private YamlStore store;
    private FileConfiguration activeConfig;
    private NamespacedKey compassKey;
    private NamespacedKey companionOwnerKey;
    private NamespacedKey companionGenerationKey;
    private NamespacedKey companionPromptKey;
    private NamespacedKey companionNextDropKey;
    private NamespacedKey bossOwnerKey;
    private NamespacedKey bossRoundKey;
    private NamespacedKey bossPromptKey;
    private NamespacedKey bossStreakKey;
    private NamespacedKey bossExpiryKey;
    private NamespacedKey bossDamageMultiplierKey;
    private BukkitTask tickTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        activeConfig = getConfig();
        validateSettings();
        store = new YamlStore(this, "data.yml");
        compassKey = new NamespacedKey(this, "fate_compass");
        companionOwnerKey = new NamespacedKey(this, "companion_owner");
        companionGenerationKey = new NamespacedKey(this, "companion_generation");
        companionPromptKey = new NamespacedKey(this, "companion_prompt");
        companionNextDropKey = new NamespacedKey(this, "companion_next_drop");
        bossOwnerKey = new NamespacedKey(this, "boss_owner");
        bossRoundKey = new NamespacedKey(this, "boss_round");
        bossPromptKey = new NamespacedKey(this, "boss_prompt");
        bossStreakKey = new NamespacedKey(this, "boss_streak");
        bossExpiryKey = new NamespacedKey(this, "boss_expiry");
        bossDamageMultiplierKey = new NamespacedKey(this, "boss_damage_multiplier");

        loadCatalog();
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("kmk") != null) {
            getCommand("kmk").setExecutor(this);
            getCommand("kmk").setTabCompleter(this);
        }
        registerPendingBosses();
        for (World world : Bukkit.getWorlds()) {
            registerLoadedCompanions(world.getEntities());
            registerLoadedBosses(world.getEntities());
        }
        tickTask = Bukkit.getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
        getLogger().info("KissMarryKill is ready: " + pools.size() + " pools, " + prompts.size() + " prompts.");
    }

    @Override
    public void onDisable() {
        if (tickTask != null) tickTask.cancel();
        for (RoundSession session : new ArrayList<>(sessions.values())) {
            session.closed = true;
            Player player = Bukkit.getPlayer(session.playerId);
            if (player != null) player.closeInventory();
        }
        sessions.clear();
        liveCompanions.clear();
        companionTargets.clear();
        liveBosses.clear();
        if (store != null) store.save();
    }

    private void loadCatalog() {
        Map<String, PromptDefinition> nextPrompts = new LinkedHashMap<>();
        ConfigurationSection definitions = activeConfig.getConfigurationSection("prompts");
        if (definitions == null) throw new IllegalStateException("config.yml needs a prompts section");
        for (String id : definitions.getKeys(false)) {
            ConfigurationSection section = definitions.getConfigurationSection(id);
            if (section == null) continue;
            try {
                PromptDefinition definition = PromptDefinition.read(id.toLowerCase(Locale.ROOT), section);
                if (nextPrompts.putIfAbsent(definition.id(), definition) != null) {
                    throw new IllegalArgumentException("duplicate prompt id " + definition.id());
                }
            } catch (RuntimeException exception) {
                throw new IllegalStateException("Invalid prompts." + id + ": " + exception.getMessage(), exception);
            }
        }

        Map<String, List<PromptDefinition>> nextPools = new LinkedHashMap<>();
        ConfigurationSection poolSection = activeConfig.getConfigurationSection("pools");
        if (poolSection == null) throw new IllegalStateException("config.yml needs a pools section");
        for (String poolId : poolSection.getKeys(false)) {
            String normalizedPool = poolId.toLowerCase(Locale.ROOT);
            if (!normalizedPool.matches("[a-z0-9_-]+")) {
                throw new IllegalStateException("pool id '" + poolId + "' must use letters, numbers, underscores, or hyphens");
            }
            String poolName = activeConfig.getString("pools." + poolId + ".name", poolId);
            if (poolName == null || poolName.isBlank()) throw new IllegalStateException("pools." + poolId + ".name must not be blank");
            List<PromptDefinition> entries = nextPrompts.values().stream()
                    .filter(prompt -> prompt.pools().contains(normalizedPool))
                    .toList();
            if (entries.size() >= 3) nextPools.put(normalizedPool, entries);
            else getLogger().warning("Ignoring pool '" + poolId + "': it needs at least three valid prompts.");
        }
        if (nextPools.isEmpty()) throw new IllegalStateException("No configured pool has at least three valid prompts");
        String defaultPool = activeConfig.getString("default-pool", "easy").toLowerCase(Locale.ROOT);
        if (!nextPools.containsKey(defaultPool)) throw new IllegalStateException("default-pool '" + defaultPool + "' is not available");

        prompts.clear();
        prompts.putAll(nextPrompts);
        pools.clear();
        pools.putAll(nextPools);
    }

    private void validateSettings() {
        String costType = activeConfig.getString("cost.type", "none").toLowerCase(Locale.ROOT);
        if (!Set.of("none", "item", "levels").contains(costType)) {
            throw new IllegalStateException("cost.type must be none, item, or levels");
        }
        int costAmount = activeConfig.getInt("cost.amount", 0);
        if (costAmount < 0 || costAmount > 10000) {
            throw new IllegalStateException("cost.amount must be between 0 and 10000");
        }
        if (costType.equals("item") && costAmount > 0) {
            Material material = Material.matchMaterial(activeConfig.getString("cost.material", "EMERALD"));
            if (material == null || material.isAir()) throw new IllegalStateException("cost.material must be a usable item");
        }
        String timeoutChoice = activeConfig.getString("timeout-choice", "kiss").toUpperCase(Locale.ROOT);
        try {
            Decision.valueOf(timeoutChoice);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("timeout-choice must be kiss, marry, or kill");
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (!(sender instanceof Player player)) {
                send(sender, "<red>Only players can start a round.");
                return true;
            }
            startRound(player);
            return true;
        }

        String subcommand = args[0].toLowerCase(Locale.ROOT);
        if (subcommand.equals("streak")) {
            if (!(sender instanceof Player player)) {
                send(sender, "<red>Streaks belong to players.");
                return true;
            }
            int streak = streak(player.getUniqueId());
            send(player, "<gold>Your streak is <yellow>" + streak + "<gold>. Kiss rewards currently scale to <yellow>" +
                    String.format(Locale.ROOT, "%.1f", kissMultiplier(streak)) + "x<gold>.");
            return true;
        }
        if (subcommand.equals("pool")) {
            if (!(sender instanceof Player player)) {
                send(sender, "<red>Only players can choose a pool.");
                return true;
            }
            if (!player.hasPermission("kmk.pool")) {
                send(player, "<red>You don't have permission to change your pool.");
                return true;
            }
            if (args.length != 2) {
                send(player, "<yellow>Choose a pool: <white>" + String.join(", ", pools.keySet()));
                return true;
            }
            String pool = args[1].toLowerCase(Locale.ROOT);
            if (!pools.containsKey(pool)) {
                send(player, "<red>Unknown pool. Available: <white>" + String.join(", ", pools.keySet()));
                return true;
            }
            store.data().set(playerPath(player) + ".pool", pool);
            store.save();
            send(player, "<green>Your next round will use the <white>" + displayPool(pool) + "<green> pool.");
            return true;
        }
        if (subcommand.equals("compass")) {
            if (!sender.hasPermission("kmk.admin")) {
                send(sender, "<red>You don't have permission to give Fate Compasses.");
                return true;
            }
            if (args.length > 2) {
                send(sender, "<yellow>Usage: /kmk compass [player]");
                return true;
            }
            Player target = sender instanceof Player player ? player : null;
            if (args.length > 1) target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                send(sender, "<red>Usage: /kmk compass [player]");
                return true;
            }
            giveCompass(target);
            send(sender, "<green>Fate Compass given to <white>" + target.getName() + "<green>.");
            return true;
        }
        if (subcommand.equals("reload")) {
            if (!sender.hasPermission("kmk.admin")) {
                send(sender, "<red>You don't have permission to reload KissMarryKill.");
                return true;
            }
            FileConfiguration previous = activeConfig;
            try {
                reloadConfig();
                activeConfig = getConfig();
                validateSettings();
                loadCatalog();
                send(sender, "<green>KissMarryKill config reloaded.");
            } catch (RuntimeException exception) {
                activeConfig = previous;
                getLogger().severe("Could not load the new configuration: " + exception.getMessage());
                send(sender, "<red>Config rejected: <white>" + exception.getMessage());
            }
            return true;
        }
        send(sender, "<gold>/kmk <gray>start a round, <gold>/kmk streak <gray>check your streak, <gold>/kmk pool <name> <gray>choose a pool.");
        if (sender.hasPermission("kmk.admin")) send(sender, "<gray>Admin: /kmk compass [player], /kmk reload");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> options = new ArrayList<>(List.of("streak", "pool"));
            if (sender.hasPermission("kmk.admin")) options.addAll(List.of("compass", "reload"));
            return filter(options, args[0]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("pool")) return filter(new ArrayList<>(pools.keySet()), args[1]);
        if (args.length == 2 && args[0].equalsIgnoreCase("compass") && sender.hasPermission("kmk.admin")) {
            return filter(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[1]);
        }
        return List.of();
    }

    private boolean startRound(Player player) {
        UUID playerId = player.getUniqueId();
        if (!player.hasPermission("kmk.use")) {
            send(player, "<red>You don't have permission to play KissMarryKill.");
            return false;
        }
        RoundSession current = sessions.get(playerId);
        if (current != null) {
            send(player, "<yellow>Your current round is still open.");
            return false;
        }
        if (activeConfig.getStringList("disabled-worlds").contains(player.getWorld().getName())) {
            send(player, "<red>KissMarryKill is disabled in this world.");
            return false;
        }

        long now = System.currentTimeMillis();
        long cooldownUntil = store.data().getLong(playerPath(player) + ".cooldown-until", 0L);
        if (cooldownUntil > now) {
            long seconds = Math.max(1, (cooldownUntil - now + 999) / 1000);
            send(player, "<yellow>Next round in <white>" + formatTime(seconds) + "<yellow>.");
            return false;
        }

        String pool = store.data().getString(playerPath(player) + ".pool", activeConfig.getString("default-pool", "easy"))
                .toLowerCase(Locale.ROOT);
        List<PromptDefinition> eligible = pools.get(pool);
        if (eligible == null || eligible.size() < 3) {
            send(player, "<red>Your selected pool is not available. Ask an admin to check config.yml.");
            return false;
        }
        if (!canPay(player)) return false;

        List<PromptDefinition> choices = new ArrayList<>(eligible);
        Collections.shuffle(choices);
        choices = List.copyOf(choices.subList(0, 3));
        pay(player);
        long cooldownSeconds = Math.max(0L, Math.min(2_592_000L, activeConfig.getLong("cooldown-seconds", 600L)));
        store.data().set(playerPath(player) + ".cooldown-until", cooldownSeconds == 0 ? 0L : now + cooldownSeconds * 1000L);
        clearCompanions(playerId);

        UUID roundId = UUID.randomUUID();
        RoundSession session = new RoundSession(roundId, playerId, choices, pool, streak(playerId),
                Math.max(1, Math.min(300, activeConfig.getInt("round-seconds", 15))) * 20);
        sessions.put(playerId, session);
        renderMenu(player, session);
        player.openInventory(session.menu);
        store.save();
        return true;
    }

    private boolean canPay(Player player) {
        String type = activeConfig.getString("cost.type", "none").toLowerCase(Locale.ROOT);
        int amount = Math.max(0, activeConfig.getInt("cost.amount", 0));
        if (type.equals("none") || amount == 0) return true;
        if (type.equals("levels")) {
            if (player.getLevel() >= amount) return true;
            send(player, "<red>This round costs <white>" + amount + " XP levels<red>.");
            return false;
        }
        if (type.equals("item")) {
            Material material = Material.matchMaterial(activeConfig.getString("cost.material", "EMERALD"));
            if (material == null || material.isAir()) {
                send(player, "<red>The configured round cost is invalid. Ask an admin to check config.yml.");
                return false;
            }
            if (count(player, material) >= amount) return true;
            send(player, "<red>This round costs <white>" + amount + " " + material.name().toLowerCase(Locale.ROOT).replace('_', ' ') + "<red>.");
            return false;
        }
        send(player, "<red>Invalid cost.type in config.yml.");
        return false;
    }

    private void pay(Player player) {
        String type = activeConfig.getString("cost.type", "none").toLowerCase(Locale.ROOT);
        int amount = Math.max(0, activeConfig.getInt("cost.amount", 0));
        if (amount == 0) return;
        if (type.equals("levels")) {
            player.setLevel(player.getLevel() - amount);
        } else if (type.equals("item")) {
            Material material = Material.matchMaterial(activeConfig.getString("cost.material", "EMERALD"));
            remove(player, material, amount);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof RoundMenu menu)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        RoundSession session = sessions.get(player.getUniqueId());
        if (session == null || !session.id.equals(menu.roundId()) || session.closed || session.resolving) return;
        if (event.getRawSlot() == 49) {
            cancelSession(player, session, true);
            return;
        }
        for (int promptIndex = 0; promptIndex < CHOICE_SLOTS.length; promptIndex++) {
            for (int choiceIndex = 0; choiceIndex < CHOICE_SLOTS[promptIndex].length; choiceIndex++) {
                if (event.getRawSlot() == CHOICE_SLOTS[promptIndex][choiceIndex]) {
                    Decision choice = DECISIONS[choiceIndex];
                    for (int other = 0; other < session.decisions.length; other++) {
                        if (other != promptIndex && session.decisions[other] == choice) session.decisions[other] = null;
                    }
                    session.decisions[promptIndex] = choice;
                    if (Arrays.stream(session.decisions).allMatch(decision -> decision != null)) {
                        resolve(session, false);
                    } else {
                        renderMenu(player, session);
                    }
                    return;
                }
            }
        }
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof RoundMenu) event.setCancelled(true);
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof RoundMenu menu) || !(event.getPlayer() instanceof Player player)) return;
        RoundSession session = sessions.get(player.getUniqueId());
        if (session == null || !session.id.equals(menu.roundId()) || session.resolving || session.closed) return;
        Bukkit.getScheduler().runTask(this, () -> {
            RoundSession active = sessions.get(player.getUniqueId());
            if (active == session && !player.isOnline()) cancelSession(player, session, false);
            else if (active == session && player.getOpenInventory().getTopInventory().getHolder() != menu) cancelSession(player, session, false);
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        RoundSession session = sessions.get(event.getPlayer().getUniqueId());
        if (session != null) cancelSession(event.getPlayer(), session, false);
    }

    @EventHandler
    public void onCompassUse(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_AIR
                && event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) return;
        ItemStack item = event.getItem();
        if (item == null || !isCompass(item)) return;
        event.setCancelled(true);
        if (startRound(event.getPlayer()) && activeConfig.getBoolean("compass.consume-on-use", false)) {
            if (item.getAmount() <= 1) event.getPlayer().getInventory().setItemInMainHand(null);
            else item.setAmount(item.getAmount() - 1);
        }
    }

    private boolean isCompass(ItemStack item) {
        if (item.getType() != Material.COMPASS || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(compassKey, PersistentDataType.BYTE);
    }

    private void giveCompass(Player player) {
        ItemStack compass = new ItemStack(Material.COMPASS);
        ItemMeta meta = compass.getItemMeta();
        meta.displayName(MINI.deserialize("<gold><bold>Fate Compass</bold>"));
        meta.lore(List.of(MINI.deserialize("<gray>Right-click to open KissMarryKill.")));
        meta.getPersistentDataContainer().set(compassKey, PersistentDataType.BYTE, (byte) 1);
        compass.setItemMeta(meta);
        Map<Integer, ItemStack> overflow = player.getInventory().addItem(compass);
        overflow.values().forEach(stack -> player.getWorld().dropItemNaturally(player.getLocation(), stack));
    }

    private void renderMenu(Player player, RoundSession session) {
        if (session.menu == null) {
            RoundMenu holder = new RoundMenu(session.id);
            session.menu = holder.create("<dark_purple><bold>Kiss · Marry · Kill</bold>");
        }
        Inventory inventory = session.menu;
        inventory.clear();
        ItemStack filler = item(Material.GRAY_STAINED_GLASS_PANE, "<dark_gray> ", List.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) inventory.setItem(slot, filler);

        for (int index = 0; index < session.prompts.size(); index++) {
            PromptDefinition prompt = session.prompts.get(index);
            Decision selected = session.decisions[index];
            List<Component> promptLore = new ArrayList<>();
            promptLore.add(MINI.deserialize("<gray>" + prompt.kind().toUpperCase(Locale.ROOT) + " · " + prompt.description()));
            promptLore.add(Component.empty());
            promptLore.add(selected == null ? MINI.deserialize("<yellow>Choose one action below.") : MINI.deserialize("<green>Selected: <white>" + selected.label));
            inventory.setItem(PROMPT_SLOTS[index], item(prompt.icon(), "<white><bold>" + prompt.name(), promptLore));
            for (int choice = 0; choice < DECISIONS.length; choice++) {
                Decision decision = DECISIONS[choice];
                boolean active = selected == decision;
                int assignedPrompt = assignedPrompt(session, decision);
                String color = active ? "<green>" : decision.color;
                List<Component> lore = List.of(
                        MINI.deserialize(active ? "<green>Selected for this prompt."
                                : assignedPrompt >= 0 ? "<yellow>Currently assigned to " + session.prompts.get(assignedPrompt).name() + ". Clicking moves it here."
                                : "<gray>Click to choose."),
                        MINI.deserialize(decision.hint));
                inventory.setItem(CHOICE_SLOTS[index][choice], item(decision.icon, color + "<bold>" + decision.label, lore));
            }
        }

        int seconds = (session.remainingTicks + 19) / 20;
        inventory.setItem(4, item(Material.CLOCK, "<gold><bold>" + seconds + " seconds", List.of(
                MINI.deserialize("<gray>Choose Kiss, Marry, and Kill once each."),
                MINI.deserialize("<gray>Timeout uses <white>" + timeoutDecision().label + "<gray> first."))));
        inventory.setItem(49, item(Material.BARRIER, "<red>Forfeit this round", List.of(MINI.deserialize("<gray>Closing or forfeiting won't refund its cost."))));
        inventory.setItem(45, item(Material.PAPER, "<white>Pool: " + displayPool(session.pool), List.of(MINI.deserialize("<gray>Change it with /kmk pool <name>."))));
        inventory.setItem(53, item(Material.NETHER_STAR, "<light_purple>Current streak: " + session.streakAtStart, List.of(
                MINI.deserialize("<gray>Kiss rewards scale with your streak."))));
    }

    private ItemStack item(Material material, String name, List<Component> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(MINI.deserialize(name));
        meta.lore(lore);
        stack.setItemMeta(meta);
        return stack;
    }

    private void tick() {
        for (RoundSession session : new ArrayList<>(sessions.values())) {
            Player player = Bukkit.getPlayer(session.playerId);
            if (player == null || !player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() == null
                    || !(player.getOpenInventory().getTopInventory().getHolder() instanceof RoundMenu menu)
                    || !menu.roundId().equals(session.id)) {
                if (player != null) cancelSession(player, session, false);
                else {
                    session.closed = true;
                    sessions.remove(session.playerId);
                }
                continue;
            }
            session.remainingTicks--;
            if (session.remainingTicks <= 0) {
                fillTimeoutChoices(session);
                resolve(session, true);
            } else if (session.remainingTicks % 20 == 0) {
                renderMenu(player, session);
            }
        }
        if (Bukkit.getCurrentTick() % 10 == 0) tickCompanions();
        if (Bukkit.getCurrentTick() % 20 == 0) tickBossExpiry();
    }

    private Decision timeoutDecision() {
        try {
            return Decision.valueOf(activeConfig.getString("timeout-choice", "kiss").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            return Decision.KISS;
        }
    }

    private void fillTimeoutChoices(RoundSession session) {
        Set<Decision> used = new java.util.HashSet<>(Arrays.asList(session.decisions));
        for (int index = 0; index < session.decisions.length; index++) {
            if (session.decisions[index] != null) continue;
            Decision choice = timeoutDecision();
            if (used.contains(choice)) {
                choice = Arrays.stream(DECISIONS).filter(candidate -> !used.contains(candidate)).findFirst().orElse(Decision.KISS);
            }
            session.decisions[index] = choice;
            used.add(choice);
        }
    }

    private int assignedPrompt(RoundSession session, Decision decision) {
        for (int index = 0; index < session.decisions.length; index++) {
            if (session.decisions[index] == decision) return index;
        }
        return -1;
    }

    private void cancelSession(Player player, RoundSession session, boolean close) {
        if (session.closed || session.resolving) return;
        session.closed = true;
        sessions.remove(session.playerId, session);
        if (close && player.isOnline()) Bukkit.getScheduler().runTask(this, () -> player.closeInventory());
        if (player.isOnline()) send(player, "<yellow>Round forfeited. Its cost and cooldown still apply.");
    }

    private void resolve(RoundSession session, boolean timedOut) {
        if (session.closed || session.resolving) return;
        session.resolving = true;
        sessions.remove(session.playerId, session);
        Player player = Bukkit.getPlayer(session.playerId);
        if (player == null || !player.isOnline()) return;

        if (timedOut) send(player, "<yellow>Time. Your timeout choice was used first, then the other open actions were filled in.");
        send(player, "<gold><bold>Round locked.</bold> Your fates are being decided.");
        boolean spawnFailed = false;
        for (int index = 0; index < session.prompts.size(); index++) {
            PromptDefinition prompt = session.prompts.get(index);
            Decision decision = session.decisions[index];
            if (decision == null) decision = timeoutDecision();
            switch (decision) {
                case KISS -> applyKiss(player, prompt, session.streakAtStart);
                case MARRY -> applyMarry(player, prompt, session.id);
                case KILL -> {
                    if (!spawnBoss(player, prompt, session.id, session.streakAtStart)) spawnFailed = true;
                }
            }
        }
        String pending = pendingPath(session.playerId, session.id);
        if (spawnFailed && store.data().getInt(pending + ".remaining", 0) > 0) {
            store.data().set(pending + ".failed", true);
        }
        if (spawnFailed) send(player, "<yellow>At least one elite could not find a safe spawn spot; it was skipped.");
        store.save();
        session.closed = true;
        Bukkit.getScheduler().runTask(this, () -> player.closeInventory());
    }

    private void applyKiss(Player player, PromptDefinition prompt, int streakAtStart) {
        PromptDefinition.Kiss outcome = prompt.kiss();
        double multiplier = kissMultiplier(streakAtStart);
        for (PromptDefinition.Effect effect : outcome.effects()) {
            int ticks = (int) Math.min(72000, Math.round(effect.seconds() * multiplier * 20.0));
            player.addPotionEffect(new PotionEffect(effect.type(), ticks, effect.amplifier(), true, false, true));
        }
        giveItems(player, outcome.items(), multiplier);
        if (outcome.xp() > 0) player.giveExp(scale(outcome.xp(), multiplier));
        send(player, "<light_purple>Kissed <white>" + prompt.name() + "<light_purple>. <gray>Reward scale: " + String.format(Locale.ROOT, "%.1f", multiplier) + "x.");
    }

    private void applyMarry(Player player, PromptDefinition prompt, UUID roundId) {
        PromptDefinition.Marry outcome = prompt.marry();
        applyEffects(player, outcome.effects());
        giveItems(player, outcome.items(), 1.0);
        if (outcome.companion() == null) {
            send(player, "<green>Married <white>" + prompt.name() + "<green>. Your configured gear is yours to keep.");
            return;
        }
        Entity entity = spawnSafely(player, outcome.companion(), 3.0, roundId.hashCode(), "companion");
        if (entity == null) {
            send(player, "<yellow>Married <white>" + prompt.name() + "<yellow>, but there was no safe place for its companion.");
            return;
        }
        if (!(entity instanceof Mob companion)) {
            entity.remove();
            send(player, "<yellow>That configured companion type cannot follow you.");
            return;
        }
        companion.setPersistent(true);
        companion.setCanPickupItems(false);
        companion.customName(Component.text(prompt.name() + " (" + player.getName() + ")"));
        companion.setCustomNameVisible(true);
        companion.setTarget(null);
        if (companion instanceof Tameable tameable) {
            tameable.setOwner(player);
            tameable.setTamed(true);
        }
        if (companion instanceof AbstractSkeleton skeleton) skeleton.setShouldBurnInDay(false);
        buffCompanion(companion);
        PersistentDataContainer data = companion.getPersistentDataContainer();
        data.set(companionOwnerKey, PersistentDataType.STRING, player.getUniqueId().toString());
        data.set(companionGenerationKey, PersistentDataType.INTEGER, companionGeneration(player.getUniqueId()));
        data.set(companionPromptKey, PersistentDataType.STRING, prompt.id());
        if (outcome.passiveDrop() != null) {
            data.set(companionNextDropKey, PersistentDataType.LONG,
                    System.currentTimeMillis() + outcome.passiveDropSeconds() * 1000L);
        }
        equipCompanion(companion, outcome);
        liveCompanions.put(companion.getUniqueId(), player.getUniqueId());
        send(player, "<green>Married <white>" + prompt.name() + "<green>. Your companion will follow and defend you until it dies or you start another round.");
    }

    private void equipCompanion(Mob companion, PromptDefinition.Marry outcome) {
        if (companion.getEquipment() == null) return;
        if (outcome.helmet() != null) {
            ItemStack helmet = new ItemStack(outcome.helmet());
            companion.getEquipment().setHelmet(helmet);
            companion.getEquipment().setHelmetDropChance(0.0f);
        }
        if (outcome.mainHand() != null) {
            ItemStack weapon = new ItemStack(outcome.mainHand());
            if (outcome.enchantment() != null && outcome.enchantmentLevel() > 0) {
                weapon.addUnsafeEnchantment(outcome.enchantment(), outcome.enchantmentLevel());
            }
            companion.getEquipment().setItemInMainHand(weapon);
            companion.getEquipment().setItemInMainHandDropChance(0.0f);
        }
    }

    private void buffCompanion(LivingEntity companion) {
        Attribute maxHealth = attribute("max_health", "generic.max_health");
        Attribute attackDamage = attribute("attack_damage", "generic.attack_damage");
        scaleAttribute(companion, maxHealth, boundedMultiplier("companions.health-multiplier", 1.5), 2048.0);
        AttributeInstance health = maxHealth == null ? null : companion.getAttribute(maxHealth);
        if (health != null) companion.setHealth(health.getValue());
        scaleAttribute(companion, attackDamage, boundedMultiplier("companions.damage-multiplier", 1.25), 100.0);
    }

    private double boundedMultiplier(String path, double fallback) {
        double value = activeConfig.getDouble(path, fallback);
        return Double.isFinite(value) ? Math.max(1.0, Math.min(5.0, value)) : fallback;
    }

    private boolean spawnBoss(Player player, PromptDefinition prompt, UUID roundId, int streakAtStart) {
        Entity entity = spawnSafely(player, prompt.kill().entity(), 4.0,
                roundId.hashCode() + prompt.id().hashCode(), "elite");
        if (entity == null) return false;
        if (!(entity instanceof LivingEntity boss)) {
            entity.remove();
            return false;
        }
        if (boss instanceof Mob mob) {
            mob.setPersistent(true);
            mob.setTarget(player);
        }
        if (boss instanceof AbstractSkeleton skeleton) skeleton.setShouldBurnInDay(false);
        Attribute maxHealthAttribute = attribute("max_health", "generic.max_health");
        scaleAttribute(boss, maxHealthAttribute, prompt.kill().healthMultiplier(), 2048.0);
        AttributeInstance maxHealth = maxHealthAttribute == null ? null : boss.getAttribute(maxHealthAttribute);
        if (maxHealth != null) boss.setHealth(maxHealth.getValue());
        boss.customName(Component.text("Elite " + prompt.name()));
        boss.setCustomNameVisible(true);
        boss.setGlowing(true);
        PersistentDataContainer data = boss.getPersistentDataContainer();
        data.set(bossOwnerKey, PersistentDataType.STRING, player.getUniqueId().toString());
        data.set(bossRoundKey, PersistentDataType.STRING, roundId.toString());
        data.set(bossPromptKey, PersistentDataType.STRING, prompt.id());
        data.set(bossStreakKey, PersistentDataType.INTEGER, streakAtStart);
        long expiry = System.currentTimeMillis() + prompt.kill().lifetimeSeconds() * 1000L;
        data.set(bossExpiryKey, PersistentDataType.LONG, expiry);
        data.set(bossDamageMultiplierKey, PersistentDataType.DOUBLE, prompt.kill().damageMultiplier());
        registerPendingBoss(player.getUniqueId(), roundId, boss.getUniqueId(), expiry, true);
        liveBosses.put(boss.getUniqueId(), new BossTrack(player.getUniqueId(), roundId, expiry));
        send(player, "<dark_red>Kill chose <white>" + prompt.name() + "<dark_red>. Defeat the elite for its drop.");
        return true;
    }

    private void scaleAttribute(LivingEntity entity, Attribute attribute, double multiplier, double maximum) {
        if (attribute == null) return;
        AttributeInstance instance = entity.getAttribute(attribute);
        if (instance == null) return;
        double base = instance.getBaseValue();
        instance.setBaseValue(Math.min(maximum, Math.max(0.1, base * multiplier)));
    }

    private Attribute attribute(String modernKey, String legacyKey) {
        Attribute value = Registry.ATTRIBUTE.get(NamespacedKey.minecraft(modernKey));
        return value != null ? value : Registry.ATTRIBUTE.get(NamespacedKey.minecraft(legacyKey));
    }

    private Location safeSpawn(Player player, double radius, int seed) {
        Location origin = player.getLocation();
        World world = origin.getWorld();
        if (world == null) return null;
        for (int attempt = 0; attempt < 60; attempt++) {
            double angle = (attempt * 2.399963229728653 + (seed & 0xffff)) % (Math.PI * 2.0);
            double distance = 2.0 + (attempt % 5) * Math.max(0.5, radius / 5.0);
            int x = (int) Math.floor(origin.getX() + Math.cos(angle) * distance);
            int z = (int) Math.floor(origin.getZ() + Math.sin(angle) * distance);
            int y = origin.getBlockY() + ((attempt % 3) - 1);
            if (y < world.getMinHeight() + 1 || y >= world.getMaxHeight() - 2) continue;
            Location feet = new Location(world, x + 0.5, y, z + 0.5, origin.getYaw(), origin.getPitch());
            if (!world.getWorldBorder().isInside(feet)) continue;
            boolean clear = true;
            for (int height = 0; height < 2; height++) {
                if (!world.getBlockAt(x, y + height, z).isPassable() || world.getBlockAt(x, y + height, z).isLiquid()) {
                    clear = false;
                    break;
                }
            }
            if (!clear) continue;
            if (world.getBlockAt(x, y - 1, z).isPassable()) continue;
            if (!world.getNearbyEntities(feet, 1.0, 1.5, 1.0).isEmpty()) continue;
            return feet;
        }
        return null;
    }

    private Entity spawnSafely(Player player, EntityType type, double radius, int seed, String label) {
        for (int attempt = 0; attempt < 8; attempt++) {
            Location spawn = safeSpawn(player, radius, seed + attempt * 7919);
            if (spawn == null) continue;
            Entity entity;
            try {
                entity = player.getWorld().spawnEntity(spawn, type);
            } catch (RuntimeException exception) {
                getLogger().warning("Could not spawn configured " + label + " " + type + ": " + exception.getMessage());
                return null;
            }
            if (hasClearance(entity)) return entity;
            entity.remove();
        }
        return null;
    }

    private boolean hasClearance(Entity entity) {
        BoundingBox box = entity.getBoundingBox();
        return hasClearanceAt(entity, entity.getLocation(), box);
    }

    private boolean hasClearanceAt(Entity entity, Location destination) {
        BoundingBox box = entity.getBoundingBox().clone();
        Location current = entity.getLocation();
        box.shift(destination.getX() - current.getX(), destination.getY() - current.getY(), destination.getZ() - current.getZ());
        return hasClearanceAt(entity, destination, box);
    }

    private boolean hasClearanceAt(Entity entity, Location destination, BoundingBox box) {
        World world = destination.getWorld();
        if (world == null || !entity.isValid() || entity.isDead()) return false;
        int minX = (int) Math.floor(box.getMinX() + 0.01);
        int maxX = (int) Math.floor(box.getMaxX() - 0.01);
        int minY = (int) Math.floor(box.getMinY() + 0.01);
        int maxY = (int) Math.floor(box.getMaxY() - 0.01);
        int minZ = (int) Math.floor(box.getMinZ() + 0.01);
        int maxZ = (int) Math.floor(box.getMaxZ() - 0.01);
        if (minY < world.getMinHeight() || maxY >= world.getMaxHeight()) return false;
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    var block = world.getBlockAt(x, y, z);
                    if (!block.isPassable() || block.isLiquid()) return false;
                }
            }
        }
        double width = Math.max(1.0, entity.getWidth());
        double height = Math.max(1.5, entity.getHeight());
        for (Entity other : world.getNearbyEntities(destination, width, height, width)) {
            if (other != entity && !other.isDead() && other.getBoundingBox().overlaps(box)) return false;
        }
        return true;
    }

    private void applyEffects(Player player, List<PromptDefinition.Effect> effects) {
        for (PromptDefinition.Effect effect : effects) {
            player.addPotionEffect(new PotionEffect(effect.type(), effect.seconds() * 20, effect.amplifier(), true, false, true));
        }
    }

    private void giveItems(Player player, List<PromptDefinition.ItemReward> rewards, double multiplier) {
        for (PromptDefinition.ItemReward reward : rewards) {
            int remaining = scale(reward.amount(), multiplier);
            while (remaining > 0) {
                int stackSize = Math.min(reward.material().getMaxStackSize(), remaining);
                ItemStack stack = new ItemStack(reward.material(), stackSize);
                Map<Integer, ItemStack> overflow = player.getInventory().addItem(stack);
                overflow.values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
                remaining -= stackSize;
            }
        }
    }

    private int scale(int amount, double multiplier) {
        return Math.max(0, Math.min(256, (int) Math.round(amount * multiplier)));
    }

    private double kissMultiplier(int currentStreak) {
        int every = Math.max(1, activeConfig.getInt("streak.kiss-bonus-every", 3));
        double step = Math.max(0.0, Math.min(1.0, activeConfig.getDouble("streak.kiss-bonus-step", 0.25)));
        double cap = Math.max(1.0, Math.min(5.0, activeConfig.getDouble("streak.kiss-multiplier-cap", 3.0)));
        return Math.min(cap, 1.0 + Math.max(0, currentStreak) / every * step);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onBossDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        PersistentDataContainer data = entity.getPersistentDataContainer();
        String ownerValue = data.get(bossOwnerKey, PersistentDataType.STRING);
        if (ownerValue == null) {
            onCompanionDeath(entity);
            return;
        }
        UUID ownerId = parseUuid(ownerValue);
        UUID roundId = parseUuid(data.get(bossRoundKey, PersistentDataType.STRING));
        PromptDefinition prompt = prompts.get(data.get(bossPromptKey, PersistentDataType.STRING));
        int bossStreak = data.getOrDefault(bossStreakKey, PersistentDataType.INTEGER, 0);
        liveBosses.remove(entity.getUniqueId());
        event.getDrops().clear();
        event.setDroppedExp(0);
        Player owner = ownerId == null ? null : Bukkit.getPlayer(ownerId);
        if (prompt != null) {
            if (owner != null && owner.isOnline()) {
                giveItems(owner, prompt.kill().items(), 1.0);
                if (prompt.kill().xp() > 0) owner.giveExp(prompt.kill().xp());
            } else {
                dropItems(entity.getLocation(), prompt.kill().items());
                dropExperience(entity.getLocation(), prompt.kill().xp());
            }
            double chance = rareLootChance(bossStreak);
            if (!prompt.kill().rareItems().isEmpty() && ThreadLocalRandom.current().nextDouble() < chance) {
                if (owner != null && owner.isOnline()) giveItems(owner, prompt.kill().rareItems(), 1.0);
                else dropItems(entity.getLocation(), prompt.kill().rareItems());
                if (owner != null) send(owner, "<light_purple>Rare loot! The elite dropped its bonus reward.");
            }
        }
        if (owner != null && owner.isOnline()) send(owner, "<green>Elite defeated. Its reward is yours.");
        if (ownerId != null && roundId != null) completeKill(ownerId, roundId, entity.getUniqueId());
        onCompanionDeath(entity);
    }

    private double rareLootChance(int streakAtStart) {
        double base = Math.max(0.0, Math.min(1.0, activeConfig.getDouble("streak.rare-loot-base-chance", 0.10)));
        double step = Math.max(0.0, Math.min(0.25, activeConfig.getDouble("streak.rare-loot-step", 0.03)));
        double cap = Math.max(base, Math.min(1.0, activeConfig.getDouble("streak.rare-loot-cap", 0.75)));
        return Math.min(cap, base + Math.max(0, streakAtStart) * step);
    }

    private void dropItems(Location location, List<PromptDefinition.ItemReward> rewards) {
        for (PromptDefinition.ItemReward reward : rewards) {
            int remaining = reward.amount();
            while (remaining > 0) {
                int size = Math.min(reward.material().getMaxStackSize(), remaining);
                location.getWorld().dropItemNaturally(location, new ItemStack(reward.material(), size));
                remaining -= size;
            }
        }
    }

    private void dropExperience(Location location, int amount) {
        int remaining = amount;
        while (remaining > 0) {
            ExperienceOrb orb = location.getWorld().spawn(location, ExperienceOrb.class);
            int points = Math.min(remaining, 1000);
            orb.setExperience(points);
            remaining -= points;
        }
    }

    private void completeKill(UUID owner, UUID roundId, UUID bossId) {
        finishKill(owner, roundId, bossId, true);
    }

    private void failKill(UUID owner, UUID roundId, UUID bossId) {
        finishKill(owner, roundId, bossId, false);
    }

    private void finishKill(UUID owner, UUID roundId, UUID bossId, boolean survived) {
        String path = pendingPath(owner, roundId);
        String bossPath = path + ".bosses." + bossId;
        if (!store.data().contains(bossPath)) return;
        liveBosses.remove(bossId);
        store.data().set(bossPath, null);
        int remaining = Math.max(0, store.data().getInt(path + ".remaining", 0) - 1);
        if (!survived) store.data().set(path + ".failed", true);
        store.data().set(path + ".remaining", remaining);
        if (remaining == 0) {
            boolean failed = store.data().getBoolean(path + ".failed", false);
            store.data().set(path, null);
            if (!failed) {
                int next = streak(owner) + 1;
                store.data().set(playerPath(owner) + ".streak", next);
                Player player = Bukkit.getPlayer(owner);
                if (player != null) send(player, "<green>Kill round survived. Streak: <white>" + next + "<green>.");
            }
        }
        store.save();
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent event) {
        UUID owner = event.getEntity().getUniqueId();
        String root = "pending-kills." + owner;
        ConfigurationSection rounds = store.data().getConfigurationSection(root);
        if (rounds != null) {
            for (String round : rounds.getKeys(false)) store.data().set(root + "." + round + ".failed", true);
        }
        store.data().set(playerPath(owner) + ".streak", 0);
        store.save();
    }

    @EventHandler
    public void onTarget(EntityTargetLivingEntityEvent event) {
        if (event.getEntity() instanceof Mob targetMob && event.getTarget() instanceof Player targetPlayer) {
            for (Entity nearby : targetPlayer.getNearbyEntities(32.0, 32.0, 32.0)) {
                String owner = nearby.getPersistentDataContainer().get(companionOwnerKey, PersistentDataType.STRING);
                if (!targetPlayer.getUniqueId().toString().equals(owner)) continue;
                String promptId = nearby.getPersistentDataContainer().get(companionPromptKey, PersistentDataType.STRING);
                PromptDefinition companionPrompt = prompts.get(promptId);
                if (companionPrompt == null) continue;
                int radius = companionPrompt.marry().scareRadius();
                if (companionPrompt.marry().scares().contains(targetMob.getType())
                        && nearby.getLocation().distanceSquared(targetPlayer.getLocation()) <= radius * radius) {
                    event.setCancelled(true);
                    return;
                }
            }
        }
        if (!(event.getEntity() instanceof Mob mob)) return;
        String owner = mob.getPersistentDataContainer().get(companionOwnerKey, PersistentDataType.STRING);
        if (owner == null) return;
        if (event.getTarget() == null) {
            companionTargets.remove(mob.getUniqueId());
            mob.getPathfinder().stopPathfinding();
            return;
        }
        UUID target = event.getTarget().getUniqueId();
        UUID allowed = companionTargets.get(mob.getUniqueId());
        if (target.toString().equals(owner) || allowed == null || !allowed.equals(target)) event.setCancelled(true);
    }

    @EventHandler
    public void onPlayerHurt(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player player)) return;
        LivingEntity attacker = damageSource(event.getDamager());
        if (attacker == null) return;
        if (attacker instanceof Player) return;
        UUID owner = player.getUniqueId();
        for (Map.Entry<UUID, UUID> entry : new ArrayList<>(liveCompanions.entrySet())) {
            if (!entry.getValue().equals(owner)) continue;
            Entity entity = Bukkit.getEntity(entry.getKey());
            if (entity instanceof Mob companion) {
                companionTargets.put(companion.getUniqueId(), attacker.getUniqueId());
                companion.getPathfinder().stopPathfinding();
                companion.setTarget(attacker);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void scaleEliteDamage(EntityDamageByEntityEvent event) {
        LivingEntity source = damageSource(event.getDamager());
        if (source == null) return;
        double multiplier = source.getPersistentDataContainer()
                .getOrDefault(bossDamageMultiplierKey, PersistentDataType.DOUBLE, 1.0);
        if (Double.isFinite(multiplier) && multiplier > 1.0) event.setDamage(event.getDamage() * multiplier);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDamaged(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player) || event.getFinalDamage() <= 0.0) return;
        UUID owner = player.getUniqueId();
        Bukkit.getScheduler().runTask(this, () -> {
            Player current = Bukkit.getPlayer(owner);
            if (current == null || !current.isOnline() || current.isDead()) return;
            for (Map.Entry<UUID, UUID> entry : new ArrayList<>(liveCompanions.entrySet())) {
                if (!entry.getValue().equals(owner)) continue;
                Entity entity = Bukkit.getEntity(entry.getKey());
                if (!(entity instanceof Mob companion)) continue;
                String promptId = companion.getPersistentDataContainer().get(companionPromptKey, PersistentDataType.STRING);
                PromptDefinition prompt = prompts.get(promptId);
                if (prompt != null) applyEffects(current, prompt.marry().onOwnerHit());
            }
        });
    }

    private LivingEntity damageSource(Entity damager) {
        if (damager instanceof LivingEntity living) return living;
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof LivingEntity shooter) return shooter;
        return null;
    }

    @EventHandler
    public void onCompanionExplosion(EntityExplodeEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(companionOwnerKey, PersistentDataType.STRING)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCompanionExplosionPrime(ExplosionPrimeEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(companionOwnerKey, PersistentDataType.STRING)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEliteRemoved(EntityRemoveEvent event) {
        Entity entity = event.getEntity();
        if (!entity.getPersistentDataContainer().has(bossOwnerKey, PersistentDataType.STRING)) return;
        if (event.getCause() == EntityRemoveEvent.Cause.UNLOAD || event.getCause() == EntityRemoveEvent.Cause.DEATH) return;
        UUID owner = parseUuid(entity.getPersistentDataContainer().get(bossOwnerKey, PersistentDataType.STRING));
        UUID round = parseUuid(entity.getPersistentDataContainer().get(bossRoundKey, PersistentDataType.STRING));
        if (owner != null && round != null) failKill(owner, round, entity.getUniqueId());
        else liveBosses.remove(entity.getUniqueId());
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        for (Entity entity : event.getEntities()) {
            PersistentDataContainer data = entity.getPersistentDataContainer();
            String ownerValue = data.get(companionOwnerKey, PersistentDataType.STRING);
            if (ownerValue != null) {
                UUID owner = parseUuid(ownerValue);
                if (owner == null || data.getOrDefault(companionGenerationKey, PersistentDataType.INTEGER, -1) != companionGeneration(owner)) {
                    entity.remove();
                    continue;
                }
                liveCompanions.put(entity.getUniqueId(), owner);
            }
        }
        registerLoadedBosses(event.getEntities());
    }

    private void registerLoadedCompanions(List<Entity> entities) {
        for (Entity entity : entities) {
            String ownerValue = entity.getPersistentDataContainer().get(companionOwnerKey, PersistentDataType.STRING);
            UUID owner = parseUuid(ownerValue);
            if (owner == null) continue;
            if (entity.getPersistentDataContainer().getOrDefault(companionGenerationKey, PersistentDataType.INTEGER, -1) != companionGeneration(owner)) {
                entity.remove();
                continue;
            }
            liveCompanions.put(entity.getUniqueId(), owner);
        }
    }

    private void registerLoadedBosses(List<Entity> entities) {
        long now = System.currentTimeMillis();
        for (Entity entity : entities) {
            PersistentDataContainer data = entity.getPersistentDataContainer();
            Long expiry = data.get(bossExpiryKey, PersistentDataType.LONG);
            if (expiry == null || !data.has(bossOwnerKey, PersistentDataType.STRING)) continue;
            UUID owner = parseUuid(data.get(bossOwnerKey, PersistentDataType.STRING));
            UUID round = parseUuid(data.get(bossRoundKey, PersistentDataType.STRING));
            if (owner == null || round == null) {
                entity.remove();
                continue;
            }
            String bossPath = pendingPath(owner, round) + ".bosses." + entity.getUniqueId();
            if (!store.data().contains(bossPath)) {
                if (store.data().getInt(pendingPath(owner, round) + ".remaining", 0) <= 0) {
                    entity.remove();
                    continue;
                }
                registerPendingBoss(owner, round, entity.getUniqueId(), expiry, false);
            }
            if (expiry <= now) {
                entity.remove();
                failKill(owner, round, entity.getUniqueId());
            } else {
                liveBosses.put(entity.getUniqueId(), new BossTrack(owner, round, expiry));
            }
        }
    }

    private void registerPendingBosses() {
        ConfigurationSection owners = store.data().getConfigurationSection("pending-kills");
        if (owners == null) return;
        long now = System.currentTimeMillis();
        for (String ownerName : new ArrayList<>(owners.getKeys(false))) {
            UUID owner = parseUuid(ownerName);
            ConfigurationSection rounds = owners.getConfigurationSection(ownerName);
            if (owner == null || rounds == null) {
                store.data().set("pending-kills." + ownerName, null);
                continue;
            }
            for (String roundName : new ArrayList<>(rounds.getKeys(false))) {
                UUID round = parseUuid(roundName);
                ConfigurationSection bosses = rounds.getConfigurationSection(roundName + ".bosses");
                if (round == null) {
                    store.data().set("pending-kills." + owner + "." + roundName, null);
                    continue;
                }
                if (bosses == null) {
                    if (rounds.getInt(roundName + ".remaining", 0) > 0) {
                        getLogger().warning("Clearing an old kill round that cannot be reconciled after an upgrade for " + owner + ".");
                    }
                    store.data().set(pendingPath(owner, round), null);
                    continue;
                }
                for (String bossName : new ArrayList<>(bosses.getKeys(false))) {
                    UUID boss = parseUuid(bossName);
                    long expiry = bosses.getLong(bossName, 0L);
                    if (boss == null) {
                        String path = pendingPath(owner, round);
                        store.data().set(path + ".bosses." + bossName, null);
                        store.data().set(path + ".failed", true);
                        int remaining = Math.max(0, store.data().getInt(path + ".remaining", 0) - 1);
                        store.data().set(path + ".remaining", remaining);
                        if (remaining == 0) store.data().set(path, null);
                        continue;
                    }
                    if (expiry <= now) {
                        failKill(owner, round, boss);
                        continue;
                    }
                    liveBosses.put(boss, new BossTrack(owner, round, expiry));
                }
            }
        }
    }

    private void registerPendingBoss(UUID owner, UUID round, UUID boss, long expiry, boolean countAsNew) {
        String path = pendingPath(owner, round);
        String bossPath = path + ".bosses." + boss;
        if (!store.data().contains(bossPath)) {
            int remaining = Math.max(0, store.data().getInt(path + ".remaining", 0));
            if (countAsNew) {
                store.data().set(path + ".remaining", remaining + 1);
                if (remaining == 0) store.data().set(path + ".failed", false);
            } else if (remaining == 0) {
                return;
            }
        }
        store.data().set(bossPath, expiry);
    }

    private void onCompanionDeath(Entity entity) {
        liveCompanions.remove(entity.getUniqueId());
        companionTargets.remove(entity.getUniqueId());
    }

    private void tickCompanions() {
        for (Map.Entry<UUID, UUID> entry : new ArrayList<>(liveCompanions.entrySet())) {
            Entity entity = Bukkit.getEntity(entry.getKey());
            if (!(entity instanceof Mob companion)) {
                liveCompanions.remove(entry.getKey());
                companionTargets.remove(entry.getKey());
                continue;
            }
            UUID targetId = companionTargets.get(entry.getKey());
            if (targetId != null && Bukkit.getEntity(targetId) == null) {
                companionTargets.remove(entry.getKey());
                companion.setTarget(null);
                companion.getPathfinder().stopPathfinding();
            }
            Player owner = Bukkit.getPlayer(entry.getValue());
            if (owner == null || !owner.isOnline()) continue;
            String promptId = companion.getPersistentDataContainer().get(companionPromptKey, PersistentDataType.STRING);
            PromptDefinition prompt = prompts.get(promptId);
            if (prompt != null && prompt.marry().passiveDrop() != null
                    && companion.getPersistentDataContainer().getOrDefault(companionNextDropKey, PersistentDataType.LONG, 0L)
                    <= System.currentTimeMillis()) {
                owner.getWorld().dropItemNaturally(owner.getLocation(), new ItemStack(prompt.marry().passiveDrop()));
                companion.getPersistentDataContainer().set(companionNextDropKey, PersistentDataType.LONG,
                        System.currentTimeMillis() + prompt.marry().passiveDropSeconds() * 1000L);
            }
            if (!companion.getWorld().equals(owner.getWorld()) || companion.getLocation().distanceSquared(owner.getLocation()) > 256.0) {
                Location destination = safeSpawn(owner, 2.5, companion.getUniqueId().hashCode());
                if (destination != null && hasClearanceAt(companion, destination)) companion.teleport(destination);
                continue;
            }
            if (companion.getTarget() != null) continue;
            double distanceSquared = companion.getLocation().distanceSquared(owner.getLocation());
            if (distanceSquared > 9.0) {
                if (!companion.getPathfinder().hasPath() || Bukkit.getCurrentTick() % 20 == 0) {
                    companion.getPathfinder().moveTo(owner, 1.15);
                }
            } else if (companion.getPathfinder().hasPath()) {
                companion.getPathfinder().stopPathfinding();
            }
        }
    }

    private void tickBossExpiry() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, BossTrack> entry : new ArrayList<>(liveBosses.entrySet())) {
            BossTrack track = entry.getValue();
            if (track.expiresAt() > now) continue;
            Entity boss = Bukkit.getEntity(entry.getKey());
            if (boss != null) boss.remove();
            liveBosses.remove(entry.getKey());
            failKill(track.ownerId(), track.roundId(), entry.getKey());
        }
    }

    private void clearCompanions(UUID owner) {
        int nextGeneration = companionGeneration(owner) + 1;
        store.data().set(playerPath(owner) + ".companion-generation", nextGeneration);
        for (Map.Entry<UUID, UUID> entry : new ArrayList<>(liveCompanions.entrySet())) {
            if (!entry.getValue().equals(owner)) continue;
            Entity entity = Bukkit.getEntity(entry.getKey());
            if (entity != null) entity.remove();
            liveCompanions.remove(entry.getKey());
            companionTargets.remove(entry.getKey());
        }
    }

    private int companionGeneration(UUID owner) {
        return store.data().getInt(playerPath(owner) + ".companion-generation", 0);
    }

    private int streak(UUID player) {
        return Math.max(0, store.data().getInt(playerPath(player) + ".streak", 0));
    }

    private String playerPath(Player player) { return playerPath(player.getUniqueId()); }
    private String playerPath(UUID player) { return "players." + player; }
    private String pendingPath(UUID owner, UUID round) { return "pending-kills." + owner + "." + round; }

    private void remove(Player player, Material material, int amount) {
        int remaining = amount;
        for (int slot = 0; slot < player.getInventory().getSize() && remaining > 0; slot++) {
            ItemStack item = player.getInventory().getItem(slot);
            if (item == null || item.getType() != material) continue;
            int used = Math.min(item.getAmount(), remaining);
            remaining -= used;
            if (used == item.getAmount()) player.getInventory().setItem(slot, null);
            else item.setAmount(item.getAmount() - used);
        }
    }

    private int count(Player player, Material material) {
        int count = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (item != null && item.getType() == material) count += item.getAmount();
        }
        return count;
    }

    private String displayPool(String id) {
        return activeConfig.getString("pools." + id + ".name", id.substring(0, 1).toUpperCase(Locale.ROOT) + id.substring(1));
    }

    private String formatTime(long seconds) {
        long minutes = seconds / 60;
        long rest = seconds % 60;
        return minutes == 0 ? rest + "s" : minutes + "m " + rest + "s";
    }

    private List<String> filter(List<String> values, String query) {
        String lower = query.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(lower)).toList();
    }

    private UUID parseUuid(String value) {
        if (value == null) return null;
        try { return UUID.fromString(value); } catch (IllegalArgumentException exception) { return null; }
    }

    private void send(CommandSender sender, String message) {
        sender.sendMessage(MINI.deserialize(message));
    }

    private void send(Player player, String message) { send((CommandSender) player, message); }

    private enum Decision {
        KISS("Kiss", "<light_purple>", Material.POPPY, "<gray>Take the prompt's reward."),
        MARRY("Marry", "<green>", Material.GOLDEN_APPLE, "<gray>Gain a companion or lasting gear."),
        KILL("Kill", "<red>", Material.IRON_SWORD, "<gray>Fight its elite for loot.");

        private final String label;
        private final String color;
        private final Material icon;
        private final String hint;

        Decision(String label, String color, Material icon, String hint) {
            this.label = label;
            this.color = color;
            this.icon = icon;
            this.hint = hint;
        }
    }

    private record BossTrack(UUID ownerId, UUID roundId, long expiresAt) {}

    private static final class RoundSession {
        private final UUID id;
        private final UUID playerId;
        private final List<PromptDefinition> prompts;
        private final String pool;
        private final int streakAtStart;
        private final Decision[] decisions = new Decision[3];
        private int remainingTicks;
        private Inventory menu;
        private boolean resolving;
        private boolean closed;

        private RoundSession(UUID id, UUID playerId, List<PromptDefinition> prompts, String pool, int streakAtStart, int remainingTicks) {
            this.id = id;
            this.playerId = playerId;
            this.prompts = prompts;
            this.pool = pool;
            this.streakAtStart = streakAtStart;
            this.remainingTicks = remainingTicks;
        }
    }
}
