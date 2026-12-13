package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;

import dev.leafskins.ConfigurationService.Config;
import dev.leafskins.PlayerSkinSession.Token;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;

import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;

import java.util.*;

/** Tick-thread only. Each transition creates a new holder and a new slot map. */
final class SkinMenu implements Listener {
    private static final int PAGE_SIZE = 45;
    private final LeafSkins plugin;
    private final Map<UUID, Window> active = new HashMap<>();

    SkinMenu(LeafSkins plugin) {
        this.plugin = plugin;
    }

    private enum Action {
        PREVIOUS,
        NEXT,
        CLOSE,
        PREVIEW,
        CONFIRM,
        BACK
    }

    private record Button(Action action, Source source) {}

    private static final class Window implements InventoryHolder {
        final Player owner;
        Token token;
        final Config config;
        final long catalog;
        final int page;
        final Inventory inventory;
        final Map<Integer, Button> buttons = new HashMap<>();
        Button queued;

        Window(LeafSkins plugin, Player owner, int page, Source preview) {
            this.owner = owner;
            this.token = plugin.players.token(owner);
            this.config = plugin.config;
            this.catalog = plugin.catalogRevision;
            this.page = page;
            if (preview != null) {
                inventory = Bukkit.createInventory(this, 27, config.message("gui-confirm", ""));
                button(11, Material.LIME_DYE, "accept", Action.CONFIRM, preview);
                icon(
                        13,
                        material(preview),
                        config.message("gui-selection", label(preview)),
                        config.message("gui-warning", ""));
                button(15, Material.RED_DYE, "cancel", Action.BACK, null);
                return;
            }

            var entries = new ArrayList<>(config.defaults());
            plugin.names.forEach(name -> entries.add(Source.named(name)));
            int pages = Math.max(1, (entries.size() + PAGE_SIZE - 1) / PAGE_SIZE);
            if (page < 0 || page >= pages) throw new Failure(MISSING);
            inventory =
                    Bukkit.createInventory(
                            this, 54, config.message("title", (page + 1) + "/" + pages));
            int offset = page * PAGE_SIZE;
            var hint = config.message("gui-preview", "");
            for (int i = 0; i < PAGE_SIZE && offset + i < entries.size(); i++) {
                Source source = entries.get(offset + i);
                icon(i, material(source), config.message("gui-entry", label(source)), hint);
                buttons.put(i, new Button(Action.PREVIEW, source));
            }
            if (entries.isEmpty()) icon(22, Material.PAPER, config.message("gui-empty", ""));
            if (page > 0) button(45, Material.ARROW, "previous", Action.PREVIOUS, null);
            button(49, Material.BARRIER, "close", Action.CLOSE, null);
            if (page + 1 < pages) button(53, Material.ARROW, "next", Action.NEXT, null);
        }

        private String label(Source source) {
            return config.defaultLabels().getOrDefault(source, CommandService.label(source));
        }

        private static Material material(Source source) {
            return source.named() ? Material.NAME_TAG : Material.PAPER;
        }

        private void button(int slot, Material type, String key, Action action, Source source) {
            icon(
                    slot,
                    type,
                    config.message("gui-" + key, ""),
                    config.message("gui-hint-" + key, ""));
            buttons.put(slot, new Button(action, source));
        }

        private void icon(int slot, Material type, Component label, Component... lore) {
            var item = ItemStack.of(type);
            item.editMeta(
                    meta -> {
                        meta.customName(label.decoration(TextDecoration.ITALIC, false));
                        meta.lore(
                                Arrays.stream(lore)
                                        .map(line -> line.decoration(TextDecoration.ITALIC, false))
                                        .toList());
                    });
            inventory.setItem(slot, item);
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    void open(Player player) {
        show(player, 0, null);
    }

    private void show(Player player, int page, Source preview) {
        LeafSkinAdapter.primary();
        if (!allowed(player)) throw new Failure(DENIED);
        if (!player.getItemOnCursor().isEmpty()) throw new Failure(UNSAFE);
        var window = new Window(plugin, player, page, preview);
        var opened = player.openInventory(window.inventory);
        if (opened != null
                && opened.getTopInventory() == window.inventory
                && player.getOpenInventory().getTopInventory() == window.inventory) {
            // InventoryOpenEvent has now invalidated the previous pending GUI request.
            window.token = plugin.players.token(player);
            active.put(player.getUniqueId(), window);
        }
    }

    private boolean allowed(Player player) {
        return plugin.running
                && player.isConnected()
                && plugin.config.gui()
                && player.hasPermission("leafskins.gui");
    }

    private boolean current(Window window) {
        Player p = window.owner;
        return active.get(p.getUniqueId()) == window
                && p.getOpenInventory().getTopInventory() == window.inventory
                && plugin.config == window.config
                && plugin.catalogRevision == window.catalog
                && plugin.players.current(window.token);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Window)
            event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void click(InventoryClickEvent event) {
        var top = event.getView().getTopInventory();
        if (!(top.getHolder(false) instanceof Window window)) {
            // Creative inventory events can carry the personal view instead.
            if (event instanceof InventoryCreativeEvent
                    && event.getWhoClicked().getOpenInventory().getTopInventory().getHolder(false)
                            instanceof Window) event.setCancelled(true);
            return;
        }
        boolean denied = event.isCancelled();
        event.setCancelled(true);
        Player p = window.owner;
        if (denied
                || window.queued != null
                || event.getWhoClicked() != p
                || top != window.inventory
                || event instanceof InventoryCreativeEvent
                || event.getClick() != ClickType.LEFT
                || event.getAction() != InventoryAction.PICKUP_ALL
                || !current(window)
                || !allowed(p)
                || !p.getItemOnCursor().isEmpty()) return;
        Button button = window.buttons.get(event.getRawSlot());
        if (button == null) return;
        window.queued = button;
        if (plugin.overloaded() || !plugin.later(() -> dispatch(window, button), 1L)) {
            window.queued = null;
            plugin.tell(p, "BUSY", "");
        }
    }

    private void dispatch(Window window, Button button) {
        LeafSkinAdapter.primary();
        if (window.queued != button || !current(window)) return;
        Player p = window.owner;
        try {
            if (!allowed(p)) throw new Failure(DENIED);
            if (!p.getItemOnCursor().isEmpty()) throw new Failure(UNSAFE);
            if (button.source != null) plugin.players.checkMenuSource(p, button.source);
            switch (button.action) {
                case PREVIOUS -> show(p, window.page - 1, null);
                case NEXT -> show(p, window.page + 1, null);
                case PREVIEW -> show(p, window.page, button.source);
                case BACK -> show(p, window.page, null);
                case CLOSE -> p.closeInventory();
                case CONFIRM -> {
                    // Consume before close callbacks can re-enter the command or menu handlers.
                    active.remove(p.getUniqueId(), window);
                    p.closeInventory();
                    if (plugin.config != window.config
                            || plugin.catalogRevision != window.catalog
                            || !plugin.players.current(window.token)
                            || !allowed(p)
                            || active.containsKey(p.getUniqueId())
                            || ClientRefreshService.containerOpen(p)
                            || !p.getItemOnCursor().isEmpty()) {
                        plugin.tell(p, "UNSAFE", "");
                        return;
                    }
                    plugin.players.request(p, p, SkinApplicationService.Action.GUI, button.source);
                }
            }
        } catch (RuntimeException e) {
            plugin.error(p, e);
        } finally {
            window.queued = null;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void opened(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player p) {
            active.remove(p.getUniqueId());
            plugin.players.cancelGui(p);
        }
    }

    @EventHandler
    public void closed(InventoryCloseEvent event) {
        var top = event.getView().getTopInventory();
        if (top.getHolder(false) instanceof Window window
                && window.owner == event.getPlayer()
                && top == window.inventory) active.remove(window.owner.getUniqueId(), window);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void swap(PlayerSwapHandItemsEvent event) {
        if (event.getPlayer().getOpenInventory().getTopInventory().getHolder(false)
                instanceof Window) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void drop(PlayerDropItemEvent event) {
        if (event.getPlayer().getOpenInventory().getTopInventory().getHolder(false)
                instanceof Window) event.setCancelled(true);
    }

    void dismiss(Player p) {
        Window window = active.get(p.getUniqueId());
        if (window != null
                && window.owner == p
                && p.getOpenInventory().getTopInventory() == window.inventory) {
            active.remove(p.getUniqueId(), window);
            p.closeInventory();
        }
    }

    void quit(Player p) {
        active.computeIfPresent(p.getUniqueId(), (id, window) -> window.owner == p ? null : window);
    }

    void closeAll() {
        var windows = List.copyOf(active.values());
        active.clear();
        for (var window : windows) {
            var p = window.owner;
            if (p.isConnected() && p.getOpenInventory().getTopInventory() == window.inventory)
                p.closeInventory();
        }
    }
}
