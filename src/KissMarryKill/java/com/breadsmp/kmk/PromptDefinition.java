package com.breadsmp.kmk;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.potion.PotionEffectType;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

record PromptDefinition(
        String id,
        String kind,
        String name,
        String description,
        Material icon,
        Set<String> pools,
        Kiss kiss,
        Marry marry,
        Kill kill
) {
    static PromptDefinition read(String id, ConfigurationSection section) {
        String kindValue = section.getString("kind", "mob");
        String kind = kindValue == null ? "" : kindValue.toLowerCase(Locale.ROOT);
        String name = section.getString("name", id.replace('_', ' '));
        if (name == null) name = id.replace('_', ' ');
        String description = section.getString("description", "");
        if (description == null) description = "";
        if (name.isBlank()) throw new IllegalArgumentException("prompt " + id + " needs a name");
        Material icon = material(section.getString("icon", "PAPER"), "icon for " + id);

        Set<String> pools = new LinkedHashSet<>();
        for (String pool : section.getStringList("pools")) pools.add(pool.toLowerCase(Locale.ROOT));
        if (pools.isEmpty()) throw new IllegalArgumentException("prompt " + id + " needs at least one pool");

        ConfigurationSection kissSection = requiredSection(section, "kiss", id);
        List<Effect> kissEffects = readEffects(kissSection.getMapList("effects"), id + ".kiss");
        List<ItemReward> kissItems = readItems(kissSection.getMapList("items"), id + ".kiss");
        Kiss kiss = new Kiss(kissEffects, kissItems, nonNegative(kissSection.getInt("xp", 0), "kiss xp"));

        ConfigurationSection marrySection = requiredSection(section, "marry", id);
        EntityType companion = null;
        String companionName = marrySection.getString("companion", "").trim();
        if (!companionName.isEmpty()) {
            companion = entityType(companionName, "companion for " + id);
            if (!Mob.class.isAssignableFrom(companion.getEntityClass())) {
                throw new IllegalArgumentException("companion for " + id + " must be a mob with AI");
            }
        }
        List<Effect> marryEffects = readEffects(marrySection.getMapList("effects"), id + ".marry");
        List<Effect> onOwnerHit = readEffects(marrySection.getMapList("on-owner-hit"), id + ".marry.on-owner-hit");
        List<ItemReward> marryItems = readItems(marrySection.getMapList("items"), id + ".marry");
        Material passiveDrop = optionalMaterial(marrySection.getString("passive-drop", ""), "passive drop for " + id);
        int passiveDropSeconds = Math.max(10, Math.min(86400, marrySection.getInt("passive-drop-seconds", 60)));
        Set<EntityType> scaredEntities = new LinkedHashSet<>();
        for (String scared : marrySection.getStringList("scares")) {
            EntityType type = entityType(scared, "scared entity for " + id);
            scaredEntities.add(type);
        }
        int scareRadius = Math.max(1, Math.min(32, marrySection.getInt("scare-radius", 12)));
        Material helmet = optionalMaterial(marrySection.getString("helmet", ""), "helmet for " + id);
        Material mainHand = optionalMaterial(marrySection.getString("main-hand", ""), "main-hand item for " + id);
        String enchantmentName = marrySection.getString("enchantment", "").trim();
        int enchantmentLevel = Math.max(0, Math.min(5, marrySection.getInt("enchantment-level", 0)));
        Enchantment enchantment = null;
        if (!enchantmentName.isEmpty()) {
            enchantment = enchantment(enchantmentName);
            if (enchantment == null) throw new IllegalArgumentException("unknown enchantment '" + enchantmentName + "' for " + id);
        }
        if (companion == null && (!onOwnerHit.isEmpty() || passiveDrop != null || !scaredEntities.isEmpty()
                || helmet != null || mainHand != null || enchantment != null)) {
            throw new IllegalArgumentException("companion-only settings in " + id + ".marry need a companion");
        }
        if (passiveDrop == null && marrySection.contains("passive-drop-seconds")) {
            throw new IllegalArgumentException("passive-drop-seconds in " + id + ".marry needs passive-drop");
        }
        if (scaredEntities.isEmpty() && marrySection.contains("scare-radius")) {
            throw new IllegalArgumentException("scare-radius in " + id + ".marry needs at least one scared entity");
        }
        if (enchantment != null && mainHand == null) {
            throw new IllegalArgumentException("enchantment in " + id + ".marry needs main-hand");
        }
        if (enchantment == null && enchantmentLevel > 0) {
            throw new IllegalArgumentException("enchantment-level in " + id + ".marry needs enchantment");
        }
        Marry marry = new Marry(companion, helmet, mainHand, enchantment, enchantmentLevel, marryEffects,
                marryItems, onOwnerHit, passiveDrop, passiveDropSeconds, Set.copyOf(scaredEntities), scareRadius);

        ConfigurationSection killSection = requiredSection(section, "kill", id);
        EntityType enemy = entityType(killSection.getString("entity", ""), "kill entity for " + id);
        if (!LivingEntity.class.isAssignableFrom(enemy.getEntityClass())) {
            throw new IllegalArgumentException("kill entity for " + id + " must be a living entity");
        }
        double healthMultiplier = clamp(killSection.getDouble("health-multiplier", 1.8), 1.0, 8.0);
        double damageMultiplier = clamp(killSection.getDouble("damage-multiplier", 1.35), 1.0, 5.0);
        int lifetimeSeconds = Math.max(30, Math.min(1800, killSection.getInt("lifetime-seconds", 240)));
        List<ItemReward> killItems = readItems(killSection.getMapList("items"), id + ".kill");
        List<ItemReward> rareItems = readItems(killSection.getMapList("rare-items"), id + ".kill.rare-items");
        int xp = nonNegative(killSection.getInt("xp", 15), "kill xp");
        Kill kill = new Kill(enemy, healthMultiplier, damageMultiplier, lifetimeSeconds, killItems, rareItems, xp);

        if (!Set.of("mob", "item", "event").contains(kind)) {
            throw new IllegalArgumentException("kind for " + id + " must be mob, item, or event");
        }
        if (companion == null && marryItems.isEmpty() && marryEffects.isEmpty()) {
            throw new IllegalArgumentException("marry outcome for " + id + " needs a companion, item, or effect");
        }
        if (kissEffects.isEmpty() && kissItems.isEmpty() && kiss.xp() == 0) {
            throw new IllegalArgumentException("kiss outcome for " + id + " is empty");
        }
        return new PromptDefinition(id, kind, name, description, icon, Set.copyOf(pools), kiss, marry, kill);
    }

    private static ConfigurationSection requiredSection(ConfigurationSection parent, String key, String id) {
        ConfigurationSection result = parent.getConfigurationSection(key);
        if (result == null) throw new IllegalArgumentException("prompt " + id + " is missing " + key);
        return result;
    }

    private static List<ItemReward> readItems(List<java.util.Map<?, ?>> rawItems, String path) {
        List<ItemReward> result = new ArrayList<>();
        for (java.util.Map<?, ?> raw : rawItems) {
            Object materialValue = raw.get("material");
            String materialName = materialValue == null ? "" : materialValue.toString();
            Material material = material(materialName, "item in " + path);
            Object amountValue = raw.get("amount");
            int amount = amountValue instanceof Number number ? number.intValue() : 1;
            if (amount < 1 || amount > 256) throw new IllegalArgumentException("item amount in " + path + " must be between 1 and 256");
            result.add(new ItemReward(material, amount));
        }
        return List.copyOf(result);
    }

    private static List<Effect> readEffects(List<java.util.Map<?, ?>> rawEffects, String path) {
        List<Effect> result = new ArrayList<>();
        for (java.util.Map<?, ?> raw : rawEffects) {
            Object typeValue = raw.get("type");
            String typeName = typeValue == null ? "" : typeValue.toString();
            NamespacedKey key = namespacedKey(typeName);
            if (key == null) throw new IllegalArgumentException("unknown potion effect '" + typeName + "' in " + path);
            PotionEffectType type = RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT).get(key);
            if (type == null) throw new IllegalArgumentException("unknown potion effect '" + typeName + "' in " + path);
            Object secondsValue = raw.get("seconds");
            int seconds = secondsValue instanceof Number number ? number.intValue() : 30;
            Object amplifierValue = raw.get("amplifier");
            int amplifier = amplifierValue instanceof Number number ? number.intValue() : 0;
            if (seconds < 1 || seconds > 3600 || amplifier < 0 || amplifier > 4) {
                throw new IllegalArgumentException("effect in " + path + " must use 1-3600 seconds and amplifier 0-4");
            }
            result.add(new Effect(type, seconds, amplifier));
        }
        return List.copyOf(result);
    }

    private static Material optionalMaterial(String value, String label) {
        return value == null || value.isBlank() ? null : material(value, label);
    }

    private static Material material(String value, String label) {
        Material result = Material.matchMaterial(value == null ? "" : value.trim());
        if (result == null || result.isAir()) throw new IllegalArgumentException("unknown or unusable material '" + value + "' for " + label);
        return result;
    }

    private static EntityType entityType(String value, String label) {
        NamespacedKey key = namespacedKey(value);
        if (key == null) throw new IllegalArgumentException("unknown entity type '" + value + "' for " + label);
        EntityType result = Registry.ENTITY_TYPE.get(key);
        if (result == null || result.getEntityClass() == null) throw new IllegalArgumentException("unknown entity type '" + value + "' for " + label);
        return result;
    }

    private static Enchantment enchantment(String value) {
        NamespacedKey key = namespacedKey(value);
        if (key == null) return null;
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT).get(key);
    }

    private static NamespacedKey namespacedKey(String value) {
        String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) return null;
        try {
            NamespacedKey parsed = NamespacedKey.fromString(normalized);
            if (parsed != null) return parsed;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        if (!normalized.matches("[a-z0-9/._-]+")) return null;
        try {
            return NamespacedKey.minecraft(normalized);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static int nonNegative(int value, String label) {
        if (value < 0 || value > 10000) throw new IllegalArgumentException(label + " must be between 0 and 10000");
        return value;
    }

    private static double clamp(double value, double min, double max) {
        return Double.isFinite(value) ? Math.max(min, Math.min(max, value)) : min;
    }

    record Effect(PotionEffectType type, int seconds, int amplifier) {}
    record ItemReward(Material material, int amount) {}
    record Kiss(List<Effect> effects, List<ItemReward> items, int xp) {}
    record Marry(EntityType companion, Material helmet, Material mainHand, Enchantment enchantment,
                 int enchantmentLevel, List<Effect> effects, List<ItemReward> items, List<Effect> onOwnerHit,
                 Material passiveDrop, int passiveDropSeconds, Set<EntityType> scares, int scareRadius) {}
    record Kill(EntityType entity, double healthMultiplier, double damageMultiplier, int lifetimeSeconds,
                List<ItemReward> items, List<ItemReward> rareItems, int xp) {}
}
