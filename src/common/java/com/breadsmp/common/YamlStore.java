package com.breadsmp.common;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;

/** Durable local store used when the optional SQL driver is not bundled by the server. */
public final class YamlStore {
    private final File file;
    private final YamlConfiguration data;

    public YamlStore(JavaPlugin plugin, String name) {
        this.file = new File(plugin.getDataFolder(), name);
        this.data = YamlConfiguration.loadConfiguration(file);
    }

    public YamlConfiguration data() { return data; }

    public void save() {
        try {
            if (!file.getParentFile().exists() && !file.getParentFile().mkdirs()) {
                throw new IOException("Could not create " + file.getParentFile());
            }
            data.save(file);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not save " + file, exception);
        }
    }
}
