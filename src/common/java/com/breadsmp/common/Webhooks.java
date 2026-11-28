package com.breadsmp.common;

import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** Optional, dependency-free Discord webhook delivery for premium server events. */
public final class Webhooks {
    private static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    private Webhooks() { }

    public static void send(JavaPlugin plugin, String url, String message) {
        if (url == null || url.isBlank() || message == null || message.isBlank()) return;
        if (!url.startsWith("https://discord.com/api/webhooks/") && !url.startsWith("https://discordapp.com/api/webhooks/")) return;
        String body = "{\"content\":\"" + escape(message) + "\"}";
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
        } catch (IllegalArgumentException invalidUrl) {
            plugin.getLogger().warning("Invalid Discord webhook URL in configuration.");
            return;
        }
        CLIENT.sendAsync(request, HttpResponse.BodyHandlers.discarding()).exceptionally(error -> { plugin.getLogger().warning("Discord webhook failed: " + error.getMessage()); return null; });
    }

    private static String escape(String value) { return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "\\r").replace("\n", "\\n"); }
}
