package dev.leafskins;

import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;

final class ClientRefreshService {
    enum Plan {
        SKIP,
        DEFER,
        LEAF_VISIBLE_VIEWERS
    }

    static Plan plan(boolean same, boolean unsafe) {
        if (same) return Plan.SKIP;
        return unsafe ? Plan.DEFER : Plan.LEAF_VISIBLE_VIEWERS;
    }

    static boolean containerOpen(Player p) {
        var type = p.getOpenInventory().getType();
        return type != InventoryType.CRAFTING && type != InventoryType.CREATIVE;
    }

    static boolean unsafe(Player p) {
        return p.isDead()
                || !p.isValid()
                || p.isSleeping()
                || p.isInsideVehicle()
                || !p.getPassengers().isEmpty()
                || containerOpen(p)
                || !p.getItemOnCursor().isEmpty();
    }
}
