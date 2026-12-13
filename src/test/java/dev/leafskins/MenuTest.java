package dev.leafskins;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.destroystokyo.paper.profile.PlayerProfile;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;

class MenuTest {
    private final UUID id = UUID.randomUUID();
    private final BlockingQueue<Runnable> callbacks = new LinkedBlockingQueue<>();
    private final Set<String> revoked = new HashSet<>();
    private final Texture skin = TestData.skin("forest");
    private final SkinRepository db = mock(SkinRepository.class);
    private final LeafSkins plugin = mock(LeafSkins.class);
    private final SkinMenu menu = new SkinMenu(plugin);
    private final SkinApplicationService players = new SkinApplicationService(plugin);
    private final Player p = mock(Player.class);
    private final PlayerInventory bag = mock(PlayerInventory.class);
    private final PlayerProfile profile = mock(PlayerProfile.class);
    private final ItemStack cursor = mock(ItemStack.class);
    private MockedStatic<Bukkit> bukkit;
    private MockedStatic<ClientRefreshService> refresh;
    private MockedStatic<ItemStack> stacks;
    private InventoryView view, crafting;
    private boolean scheduling = true;
    private final Map<Inventory, Set<Integer>> slots = new IdentityHashMap<>();

    private InventoryView view(Player owner, Inventory top) {
        InventoryView result = mock(InventoryView.class);
        when(result.getTopInventory()).thenReturn(top);
        when(result.getBottomInventory()).thenReturn(bag);
        when(result.getPlayer()).thenReturn(owner);
        return result;
    }

    @BeforeEach
    void setup(@TempDir Path root) throws Exception {
        // JavaPlugin is normally constructed by the Leaf plugin classloader.
        for (var entry :
                Map.of(
                                "players",
                                players,
                                "metrics",
                                new MetricsService(),
                                "menus",
                                menu,
                                "editing",
                                new HashSet<String>())
                        .entrySet()) {
            var field = LeafSkins.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(plugin, entry.getValue());
        }
        when(plugin.editing(any())).thenCallRealMethod();
        doCallRealMethod().when(plugin).edit(any(), anyString(), any());
        plugin.running = true;
        plugin.jobs = new RequestCoordinator(8, plugin.metrics);
        var config = new ConfigurationService(root).load(null);
        plugin.names = List.of("forest");
        var resolver =
                new SkinResolver(
                        config.infra(),
                        db,
                        null,
                        plugin.jobs,
                        plugin.metrics,
                        System::currentTimeMillis);
        plugin.runtime =
                new LeafSkins.Services(
                        db, null, resolver, new SkinService(TestData.validator, resolver));
        when(db.named(anyString())).thenReturn(skin);
        doAnswer(call -> callbacks.add(call.getArgument(0))).when(plugin).main(any());
        when(plugin.later(any(), anyLong()))
                .thenAnswer(call -> scheduling && callbacks.add(call.getArgument(0)));
        when(p.getUniqueId()).thenReturn(id);
        when(p.getName()).thenReturn("viewer");
        when(p.isConnected()).thenReturn(true);
        when(p.isValid()).thenReturn(true);
        when(p.getInventory()).thenReturn(bag);
        when(p.getPlayerProfile()).thenReturn(profile);
        when(p.hasPermission(anyString()))
                .thenAnswer(call -> !revoked.contains(call.getArgument(0)));
        when(profile.getId()).thenReturn(id);
        when(profile.getName()).thenReturn("viewer");
        when(p.getItemOnCursor()).thenReturn(cursor);
        when(cursor.isEmpty()).thenReturn(true);
        view = crafting = view(p, mock(Inventory.class));
        when(p.getOpenInventory()).thenAnswer(call -> view);
        doAnswer(
                        call -> {
                            menu.closed(new InventoryCloseEvent(view));
                            view = crafting;
                            return null;
                        })
                .when(p)
                .closeInventory();
        when(p.openInventory(any(Inventory.class)))
                .thenAnswer(
                        call -> {
                            if (view != crafting) p.closeInventory();
                            view = view(p, call.getArgument(0));
                            menu.opened(new InventoryOpenEvent(view));
                            return view;
                        });
        refresh = mockStatic(ClientRefreshService.class);
        refresh.when(() -> ClientRefreshService.containerOpen(p))
                .thenAnswer(call -> view != crafting);
        refresh.when(() -> ClientRefreshService.unsafe(p)).thenCallRealMethod();
        refresh.when(() -> ClientRefreshService.plan(anyBoolean(), anyBoolean()))
                .thenCallRealMethod();
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
        bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(p);
        bukkit.when(
                        () ->
                                Bukkit.createInventory(
                                        any(InventoryHolder.class), anyInt(), any(Component.class)))
                .thenAnswer(
                        call -> {
                            Inventory inv = mock(Inventory.class);
                            when(inv.getHolder(false)).thenReturn(call.getArgument(0));
                            when(inv.getSize()).thenReturn(call.getArgument(1));
                            slots.put(inv, new HashSet<>());
                            doAnswer(write -> slots.get(inv).add(write.getArgument(0)))
                                    .when(inv)
                                    .setItem(anyInt(), any());
                            return inv;
                        });
        stacks = mockStatic(ItemStack.class);
        stacks.when(() -> ItemStack.of(any(Material.class))).thenReturn(mock(ItemStack.class));
        players.join(p);
        plugin.config = config;
    }

    @AfterEach
    void stop() {
        if (stacks != null) stacks.close();
        if (bukkit != null) bukkit.close();
        if (refresh != null) refresh.close();
        if (plugin.jobs != null) {
            plugin.jobs.close();
            plugin.jobs.drain();
        }
    }

    private void tick() throws Exception {
        var work = callbacks.poll(3, TimeUnit.SECONDS);
        assertNotNull(work);
        work.run();
    }

    private void click(int raw) {
        click(view, raw, ClickType.LEFT, InventoryAction.PICKUP_ALL);
    }

    private void click(InventoryView from, int raw, ClickType type, InventoryAction action) {
        var event =
                new InventoryClickEvent(from, InventoryType.SlotType.CONTAINER, raw, type, action);
        menu.click(event);
        assertTrue(event.isCancelled());
    }

    private void preview() throws Exception {
        menu.open(p);
        click(0);
        tick();
        assertEquals(Set.of(11, 13, 15), slots.get(view.getTopInventory()));
    }

    @Test
    void acceptsOnceWithFullInventory() throws Exception {
        when(bag.firstEmpty()).thenReturn(-1);
        clearInvocations(bag);
        preview();
        click(11);
        click(11);
        assertEquals(1, callbacks.size());
        tick();
        assertSame(crafting, view);
        tick();
        tick();
        verify(p, times(1)).setPlayerProfile(profile);
        verify(db, times(1)).save(id, new SkinRepository.Preference(Source.named("forest"), skin));
        verify(plugin).tell(p, "applied", "");
        verifyNoInteractions(bag);
        assertTrue(callbacks.isEmpty());
    }

    private void unchanged() {
        assertTrue(callbacks.isEmpty());
        verify(p, never()).setPlayerProfile(any());
        verify(p, never()).setItemOnCursor(any());
        verifyNoInteractions(bag);
        verify(db, never()).save(any(), any());
        verify(db, never()).define(any(), any());
        assertEquals("original", players.info(p));
    }

    @Test
    void movementNeverDispatchesOrMutates() throws Exception {
        preview();
        var top = view.getTopInventory();
        clearInvocations(top);
        for (var type : ClickType.values()) {
            if (type != ClickType.LEFT) click(view, 11, type, InventoryAction.PICKUP_ALL);
            click(view, 27, type, InventoryAction.MOVE_TO_OTHER_INVENTORY);
            click(view, -999, type, InventoryAction.DROP_ALL_CURSOR);
        }
        for (var action : InventoryAction.values())
            if (action != InventoryAction.PICKUP_ALL) click(view, 11, ClickType.LEFT, action);
        click(13);
        click(27);
        click(-999);
        var cancelled =
                new InventoryClickEvent(
                        view,
                        InventoryType.SlotType.CONTAINER,
                        11,
                        ClickType.LEFT,
                        InventoryAction.PICKUP_ALL);
        cancelled.setCancelled(true);
        menu.click(cancelled);
        for (var destinations : List.of(Map.of(11, cursor, 27, cursor), Map.of(29, cursor))) {
            var drag = new InventoryDragEvent(view, cursor, cursor, false, destinations);
            menu.drag(drag);
            assertTrue(drag.isCancelled());
        }
        var creative =
                new InventoryCreativeEvent(crafting, InventoryType.SlotType.CONTAINER, 11, cursor);
        menu.click(creative);
        assertTrue(creative.isCancelled());
        var swap = new PlayerSwapHandItemsEvent(p, cursor, cursor);
        menu.swap(swap);
        assertTrue(swap.isCancelled());
        var drop = new PlayerDropItemEvent(p, mock(org.bukkit.entity.Item.class));
        menu.drop(drop);
        assertTrue(drop.isCancelled());
        when(cursor.isEmpty()).thenReturn(false);
        click(11);
        verify(top, never()).setItem(anyInt(), any());
        verify(view, never()).setItem(anyInt(), any());
        verify(view, never()).setCursor(any());
        verifyNoInteractions(db);
        unchanged();
    }

    @Test
    void foreignPlayerAndDifferentInventoryWithSameHolderAreRejected() throws Exception {
        preview();
        var another = mock(Player.class);
        when(another.getUniqueId()).thenReturn(id);
        click(
                view(another, view.getTopInventory()),
                11,
                ClickType.LEFT,
                InventoryAction.PICKUP_ALL);
        var duplicate = mock(Inventory.class);
        var holder = view.getTopInventory().getHolder(false);
        when(duplicate.getHolder(false)).thenReturn(holder);
        click(view(p, duplicate), 11, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        unchanged();
    }

    @Test
    void paginationBackAndClose() throws Exception {
        plugin.names = IntStream.range(0, 46).mapToObj(i -> "item" + i).toList();
        menu.open(p);
        var first = view;
        assertEquals(47, slots.get(first.getTopInventory()).size());
        assertTrue(slots.get(first.getTopInventory()).containsAll(List.of(0, 44, 49, 53)));
        click(45);
        assertTrue(callbacks.isEmpty());
        click(53);
        tick();
        assertEquals(Set.of(0, 45, 49), slots.get(view.getTopInventory()));
        click(first, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        click(53);
        assertTrue(callbacks.isEmpty());
        click(0);
        tick();
        click(15);
        tick();
        assertEquals(Set.of(0, 45, 49), slots.get(view.getTopInventory()));
        click(45);
        tick();
        assertEquals(slots.get(first.getTopInventory()), slots.get(view.getTopInventory()));
        click(49);
        tick();
        assertSame(crafting, view);
        unchanged();
    }

    @Test
    void emptyCatalogHasNoSourceAction() {
        plugin.names = List.of();
        menu.open(p);
        assertEquals(Set.of(22, 49), slots.get(view.getTopInventory()));
        click(22);
        unchanged();
    }

    @Test
    void closeAndReopenInvalidateQueuedConfirmation() throws Exception {
        preview();
        click(11);
        p.closeInventory();
        menu.open(p);
        var replacement = view;
        tick();
        assertSame(replacement, view);
        verifyNoInteractions(db);
        unchanged();
    }

    @Test
    void lateResolutionCannotContinueInNewMenu() throws Exception {
        preview();
        click(11);
        tick();
        menu.open(p);
        var replacement = view;
        tick();
        assertSame(replacement, view);
        unchanged();
    }

    @Test
    void disconnectAndReconnectInvalidateCompletion() throws Exception {
        preview();
        click(11);
        tick();
        menu.quit(p);
        players.quit(p);
        var config = plugin.config;
        plugin.config = null;
        players.join(p);
        plugin.config = config;
        tick();
        unchanged();
    }

    @Test
    void schedulingRejectionDoesNotConsumeWindow() throws Exception {
        preview();
        scheduling = false;
        click(11);
        unchanged();
        scheduling = true;
        click(15);
        tick();
        assertEquals(54, view.getTopInventory().getSize());
        unchanged();
    }

    @Test
    void revokedPermissionBeforeDispatchOrApplication() throws Exception {
        preview();
        click(11);
        revoked.add("leafskins.select");
        tick();
        verifyNoInteractions(db);
        unchanged();
        revoked.clear();
        click(11);
        tick();
        revoked.add("leafskins.gui");
        tick();
        unchanged();
    }

    @Test
    void changedCatalogAndReloadDiscardStaleChoices() throws Exception {
        preview();
        click(11);
        tick();
        plugin.catalogRevision++;
        tick();
        unchanged();
        preview();
        click(11);
        players.invalidate();
        menu.closeAll();
        tick();
        assertSame(crafting, view);
        unchanged();
    }

    @Test
    void commandAndDeferredRetryRecheckSourcePermission() throws Exception {
        var stack = mock(io.papermc.paper.command.brigadier.CommandSourceStack.class);
        when(stack.getSender()).thenReturn(p);
        new CommandService(plugin, false).execute(stack, new String[] {"select", "forest"});
        refresh.when(() -> ClientRefreshService.unsafe(p)).thenReturn(true);
        tick();
        verify(plugin).later(any(), eq(20L));
        revoked.add("leafskins.select");
        refresh.when(() -> ClientRefreshService.unsafe(p)).thenReturn(false);
        tick();
        unchanged();
    }

    @Test
    void adminLosingVisibilityCannotApply() throws Exception {
        var admin = mock(Player.class);
        UUID adminId = UUID.randomUUID();
        bukkit.when(() -> Bukkit.getPlayer(adminId)).thenReturn(admin);
        when(admin.getUniqueId()).thenReturn(adminId);
        when(admin.isConnected()).thenReturn(true);
        when(admin.hasPermission("leafskins.admin.set")).thenReturn(true);
        when(admin.canSee(p)).thenReturn(true);
        players.request(p, admin, SkinApplicationService.Action.ADMIN_SET, Source.named("forest"));
        when(admin.canSee(p)).thenReturn(false);
        tick();
        unchanged();
    }

    @Test
    void applicationFailureNeverSaves() throws Exception {
        doThrow(new IllegalStateException()).when(p).setPlayerProfile(any());
        preview();
        click(11);
        tick();
        tick();
        verify(plugin).error(eq(p), any(IllegalStateException.class));
        verify(db, never()).save(any(), any());
        assertEquals("original", players.info(p));
        assertTrue(callbacks.isEmpty());
    }

    @Test
    void failedSaveIsReportedAndCompletionCannotBeReplayed() throws Exception {
        doThrow(new Failure(Failure.Kind.STORAGE)).when(db).save(any(), any());
        preview();
        click(11);
        tick();
        var completion = callbacks.poll(3, TimeUnit.SECONDS);
        assertNotNull(completion);
        completion.run();
        completion.run();
        tick();
        verify(p, times(1)).setPlayerProfile(profile);
        verify(db, times(1)).save(eq(id), any());
        verify(plugin).tell(p, "unsaved", "");
        verify(plugin, never()).tell(p, "applied", "");
        assertTrue(callbacks.isEmpty());
    }

    @Test
    void legacyMessagesUseLocalizedDefaultsAndLiteralValues(@TempDir Path root) throws Exception {
        var files = new ConfigurationService(root);
        var original = files.load(null);
        var config = root.resolve("config.yml");
        Files.writeString(config, Files.readString(config).replace("en_US", "vi_VN"));
        var messages = root.resolve("messages/vi_VN.yml");
        String legacy =
                Files.readString(messages)
                        .replaceAll("(?m)^gui-.*$", "")
                        .replaceAll("(?m)^title:.*$", "title: 'Custom <value>'");
        Files.writeString(messages, legacy);
        var loaded = files.load(original);
        var plain = PlainTextComponentSerializer.plainText();
        assertEquals("Custom 1/2", plain.serialize(loaded.message("title", "1/2")));
        assertEquals("[✔ ᴄʜấᴘ ɴʜậɴ]", plain.serialize(loaded.message("gui-accept", "")));
        assertEquals("[✖ ᴛừ ᴄʜốɪ]", plain.serialize(loaded.message("gui-cancel", "")));
        assertEquals(
                "✦ sᴋɪɴ ▪ @Alex<red>",
                plain.serialize(loaded.message("gui-selection", "@Alex<red>")));
        assertEquals(legacy, Files.readString(messages));
    }

    @Test
    void sqliteDenialAndDuplicateConfirmation(@TempDir Path root) throws Exception {
        var infra = plugin.config.infra();
        try (var store = new JdbcRepository(root, infra, TestData.validator, plugin.metrics)) {
            plugin.names = store.define("forest", skin);
            var resolver =
                    new SkinResolver(
                            infra,
                            store,
                            null,
                            plugin.jobs,
                            plugin.metrics,
                            System::currentTimeMillis);
            plugin.runtime =
                    new LeafSkins.Services(
                            store, null, resolver, new SkinService(TestData.validator, resolver));
            preview();
            click(11);
            tick();
            revoked.add("leafskins.select");
            tick();
            assertNull(store.read(id));
            unchanged();
            revoked.clear();
            preview();
            click(11);
            click(11);
            tick();
            tick();
            tick();
            assertEquals(
                    new SkinRepository.Preference(Source.named("forest"), skin), store.read(id));
            try (var con =
                            java.sql.DriverManager.getConnection(
                                    "jdbc:sqlite:" + root.resolve("skins.db"));
                    var query = con.createStatement();
                    var rows = query.executeQuery("SELECT revision FROM ls_player")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getLong(1));
                assertFalse(rows.next());
            }
        }
    }

    @Test
    void commandSupersedesQueuedMenuChoice() throws Exception {
        preview();
        click(11);
        players.request(p, p, SkinApplicationService.Action.SELECT, Source.named("newer"));
        assertSame(crafting, view);
        tick();
        tick();
        tick();
        verify(db, never()).named("forest");
        verify(db).save(id, new SkinRepository.Preference(Source.named("newer"), skin));
        verify(p, times(1)).setPlayerProfile(profile);
    }

    @Test
    void catalogEditInvalidatesVisibleConfirmation() throws Exception {
        preview();
        when(db.define("forest", null)).thenReturn(List.of());
        plugin.edit(p, "forest", null);
        click(11);
        tick();
        tick();
        assertSame(crafting, view);
        assertEquals(List.of(), plugin.names);
        verify(db, times(1)).define("forest", null);
        verify(db, never()).save(any(), any());
        verify(p, never()).setPlayerProfile(any());
    }

    @Test
    void adminRevocationBeforeCatalogWrite() throws Exception {
        plugin.edit(p, "other", Source.named("forest"));
        revoked.add("leafskins.admin.create");
        tick();
        assertFalse(plugin.editing(Source.named("other")));
        unchanged();
    }

    @Test
    void permissionChangeDuringLeafRefreshPreventsPersistence() throws Exception {
        doAnswer(call -> revoked.add("leafskins.gui")).when(p).setPlayerProfile(any());
        preview();
        click(11);
        tick();
        tick();
        verify(p).setPlayerProfile(profile);
        verify(db, never()).save(any(), any());
        verify(plugin, never()).tell(p, "applied", "");
        assertTrue(callbacks.isEmpty());
    }

    @Test
    void blockedFallbackIsRecheckedAfterResolution(@TempDir Path root) throws Exception {
        var loader = new ConfigurationService(root);
        var c = loader.load(null);
        Files.writeString(
                root.resolve("skins.yml"),
                "defaults: ['@forest']\n"
                        + "random-default: false\n"
                        + "blacklist: []\n"
                        + "protected: ['@forest']\n");
        plugin.config = loader.load(c);
        var skins = mock(SkinService.class);
        when(skins.restore(any(), any(), any(), anyBoolean(), anyBoolean(), anyBoolean(), any()))
                .thenReturn(new SkinService.Choice(null, skin, Source.named("forest"), false));
        plugin.runtime = new LeafSkins.Services(db, null, null, skins);
        players.request(p, p, SkinApplicationService.Action.RESET, null);
        revoked.add("leafskins.protected");
        tick();
        unchanged();
    }

    @Test
    void defaultLabelsPreserveCaseAndPermissionsComeFromCanonicalSource(@TempDir Path root)
            throws Exception {
        var files = new ConfigurationService(root);
        var c = files.load(null);
        Files.writeString(
                root.resolve("skins.yml"),
                "defaults: ['Alex', '"
                        + id
                        + "', '@Forest']\nrandom-default: false\nblacklist: []\nprotected: []\n");
        plugin.config = files.load(c);
        assertEquals("Alex", plugin.config.defaultLabels().get(Source.account("alex")));
        assertEquals(
                id.toString(), plugin.config.defaultLabels().get(Source.account(id.toString())));
        assertEquals("@Forest", plugin.config.defaultLabels().get(Source.named("forest")));
        revoked.addAll(List.of("leafskins.set", "leafskins.uuid", "leafskins.select"));
        menu.open(p);
        var catalog = view;
        for (int slot = 0; slot < 3; slot++) {
            click(slot);
            tick();
            assertSame(catalog, view);
        }
        verifyNoInteractions(db);
        unchanged();
    }

    @Test
    void resolutionFailureDoesNotApplyOrSave() throws Exception {
        when(db.named("forest")).thenThrow(new Failure(Failure.Kind.MISSING));
        preview();
        click(11);
        tick();
        tick();
        verify(plugin).error(eq(p), any(Failure.class));
        unchanged();
    }

    @Test
    void unrelatedWindowCancelsConfirmedLookupEvenWhenItClosesBeforeCompletion() throws Exception {
        preview();
        click(11);
        tick();
        p.openInventory(mock(Inventory.class));
        p.closeInventory();
        tick();
        unchanged();
    }
}
