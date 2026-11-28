package com.breadsmp.common;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;

/** Small, version-safe helpers for public custom items and recipes. */
public final class CustomContent {
    private CustomContent() { }

    public static ItemStack item(JavaPlugin plugin, Material material, String name, int modelData) {
        ItemStack result = new ItemStack(material);
        ItemMeta meta = result.getItemMeta();
        meta.displayName(Text.component(name, Map.of()));
        meta.setCustomModelData(modelData);
        result.setItemMeta(meta);
        return result;
    }

    public static void shaped(JavaPlugin plugin, String key, ItemStack result, String[] shape, Map<Character, Material> ingredients) {
        NamespacedKey namespacedKey = new NamespacedKey(plugin, key);
        Bukkit.removeRecipe(namespacedKey);
        ShapedRecipe recipe = new ShapedRecipe(namespacedKey, result);
        recipe.shape(shape);
        ingredients.forEach(recipe::setIngredient);
        Bukkit.addRecipe(recipe);
    }

    public static void shapeless(JavaPlugin plugin, String key, ItemStack result, Map<Material, Integer> ingredients) {
        NamespacedKey namespacedKey = new NamespacedKey(plugin, key);
        Bukkit.removeRecipe(namespacedKey);
        ShapelessRecipe recipe = new ShapelessRecipe(namespacedKey, result);
        ingredients.forEach((material, amount) -> { for (int i = 0; i < amount; i++) recipe.addIngredient(material); });
        Bukkit.addRecipe(recipe);
    }

    public static ItemStack cloneWithName(ItemStack original, Component name, int modelData) {
        ItemStack result = original.clone();
        ItemMeta meta = result.getItemMeta();
        meta.displayName(name);
        meta.setCustomModelData(modelData);
        result.setItemMeta(meta);
        return result;
    }
}
