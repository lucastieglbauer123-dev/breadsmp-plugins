package com.breadsmp.common;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;

public final class Text {
    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private Text() {}

    public static Component component(String raw, Map<String, ?> values) {
        String rendered = raw == null ? "" : raw;
        if (values != null) {
            for (Map.Entry<String, ?> entry : values.entrySet()) {
                rendered = rendered.replace("{" + entry.getKey() + "}", String.valueOf(entry.getValue()));
            }
        }
        return MINI.deserialize(rendered);
    }

    public static void send(CommandSender sender, String raw, Map<String, ?> values) {
        sender.sendMessage(component(raw, values));
    }

    /** Free mode deliberately uses the shipped copy so message/color customization is premium-only. */
    public static String message(JavaPlugin plugin, String path, String fallback) {
        if (!PremiumGate.serverHasPremium(plugin.getName())) return fallback;
        return plugin.getConfig().getString(path, fallback);
    }

    public static void broadcast(JavaPlugin plugin, String raw, Map<String, ?> values, boolean premium) {
        String finalText = premium ? raw : raw + " <gray>Powered by BreadSMP — upgrade at https://builtbybit.com/";
        Bukkit.broadcast(component(finalText, values));
    }
}
