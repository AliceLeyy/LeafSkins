package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;

import net.kyori.adventure.text.Component;

import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;

import java.util.*;

final class SkinMenu implements InventoryHolder {
    private final ConfigurationService.Config snapshot;
    private final Inventory inventory;
    private final Map<Integer, Source> items = new HashMap<>();
    private final int page;
    private boolean clicked;
    private boolean more;

    private SkinMenu(LeafSkins plugin, int page) {
        snapshot = plugin.config;
        this.page = page;
        inventory =
                Bukkit.createInventory(
                        this, 54, snapshot.message("title", String.valueOf(page + 1)));
        var all = new ArrayList<>(snapshot.defaults());
        plugin.names.forEach(name -> all.add(Source.named(name)));
        int offset = page * 45;
        for (int i = 0; i < 45 && offset + i < all.size(); i++) {
            var source = all.get(offset + i);
            items.put(i, source);
            icon(
                    i,
                    source.named() ? Material.NAME_TAG : Material.PAPER,
                    CommandService.label(source));
        }
        if (page > 0) icon(45, Material.ARROW, "←");
        more = offset + 45 < all.size();
        if (more) icon(53, Material.ARROW, "→");
    }

    private void icon(int slot, Material type, String label) {
        var item = ItemStack.of(type);
        item.editMeta(meta -> meta.customName(Component.text(label)));
        inventory.setItem(slot, item);
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    static void open(LeafSkins plugin, Player p, int page) {
        p.openInventory(new SkinMenu(plugin, page).inventory);
    }

    record Events(LeafSkins plugin) implements Listener {
        @EventHandler
        public void drag(InventoryDragEvent event) {
            if (event.getView().getTopInventory().getHolder(false) instanceof SkinMenu)
                event.setCancelled(true);
        }

        @EventHandler
        public void click(InventoryClickEvent event) {
            if (!(event.getView().getTopInventory().getHolder(false) instanceof SkinMenu menu))
                return;
            event.setCancelled(true);
            if (!(event.getWhoClicked() instanceof Player p) || menu.clicked) return;
            int slot = event.getRawSlot();
            var source = menu.items.get(slot);
            boolean next = slot == 53 && menu.more, previous = slot == 45 && menu.page > 0;
            if (!next && !previous && source == null) return;
            menu.clicked = true;
            plugin.later(
                    () -> {
                        if (!p.isConnected()
                                || p.getOpenInventory().getTopInventory().getHolder(false) != menu)
                            return;
                        p.closeInventory();
                        if (plugin.config != menu.snapshot || !p.hasPermission("leafskins.gui"))
                            return;
                        if (next || previous) {
                            open(plugin, p, menu.page + (next ? 1 : -1));
                            return;
                        }
                        try {
                            String node =
                                    source.named()
                                            ? "select"
                                            : source.key().startsWith("id:") ? "uuid" : "set";
                            if (!p.hasPermission("leafskins." + node)) throw new Failure(DENIED);
                            plugin.players.request(
                                    p, p, SkinApplicationService.Action.SELECT, source);
                        } catch (RuntimeException e) {
                            plugin.error(p, e);
                        }
                    },
                    1L);
        }
    }
}
