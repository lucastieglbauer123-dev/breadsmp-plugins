package com.breadsmp.common;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;

/** Optional BreadPass integration without a compile-time dependency. */
public final class PremiumGate {
    private PremiumGate() {}

    public static boolean isPremium(Player player) {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("BreadPass");
        if (plugin == null || player == null) return false;
        try {
            Method method = find(plugin.getClass(), "isPremium", Player.class);
            if (method != null) return Boolean.TRUE.equals(method.invoke(plugin, player));
            Class<?> bridge = Class.forName("com.breadsmp.breadpass.BreadPass");
            method = find(bridge, "isPremium", Player.class);
            return method != null && Boolean.TRUE.equals(method.invoke(null, player));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    /** Returns true when either this player or the server owns the plugin. */
    public static boolean hasAccess(Player player, String pluginName) {
        return isPremium(player) || serverHasPremium(pluginName);
    }

    public static boolean serverHasPremium(String pluginName) {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("BreadPass");
        if (plugin == null) return false;
        try {
            Method method = find(plugin.getClass(), "serverHasPremium", String.class);
            if (method != null) return Boolean.TRUE.equals(method.invoke(plugin, pluginName));
            Class<?> bridge = Class.forName("com.breadsmp.breadpass.BreadPass");
            method = find(bridge, "serverHasPremium", String.class);
            return method != null && Boolean.TRUE.equals(method.invoke(null, pluginName));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    private static Method find(Class<?> type, String name, Class<?> parameter) {
        try { return type.getMethod(name, parameter); }
        catch (NoSuchMethodException ignored) { return null; }
    }
}
