package com.breadsmp.kmk;

import org.bukkit.Bukkit;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import net.kyori.adventure.text.minimessage.MiniMessage;

import java.util.UUID;

final class RoundMenu implements InventoryHolder {
    private final UUID roundId;
    private Inventory inventory;

    RoundMenu(UUID roundId) {
        this.roundId = roundId;
    }

    UUID roundId() {
        return roundId;
    }

    Inventory create(String title) {
        inventory = Bukkit.createInventory(this, 54, MiniMessage.miniMessage().deserialize(title));
        return inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
