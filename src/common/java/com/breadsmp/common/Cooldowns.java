package com.breadsmp.common;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class Cooldowns {
    private final Map<String, Long> expiry = new ConcurrentHashMap<>();
    public long remaining(UUID player, String key) {
        return Math.max(0L, expiry.getOrDefault(player + ":" + key, 0L) - System.currentTimeMillis());
    }
    public boolean ready(UUID player, String key) { return remaining(player, key) <= 0; }
    public void set(UUID player, String key, long milliseconds) { expiry.put(player + ":" + key, System.currentTimeMillis() + milliseconds); }
}
