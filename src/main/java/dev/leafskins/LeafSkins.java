package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;

import dev.leafskins.ConfigurationService.Config;

import net.kyori.adventure.text.Component;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.*;

public final class LeafSkins extends JavaPlugin implements Listener {
    record Services(
            SkinRepository db, NetworkProvider network, SkinResolver resolver, SkinService skins) {
        void close() {
            try {
                network.close();
            } catch (Exception ignored) {
            }
            db.close();
        }
    }

    final MetricsService metrics = new MetricsService();
    final SkinApplicationService players = new SkinApplicationService(this);
    final SkinMenu menus = new SkinMenu(this);
    long catalogRevision;
    private final AtomicInteger callbacks = new AtomicInteger();
    private ConfigurationService files;
    private boolean loading;
    volatile boolean running;
    volatile Config config;
    volatile RequestCoordinator jobs;
    volatile Services runtime;
    volatile List<String> names = List.of();
    private final ArrayBlockingQueue<Runnable> inbox = new ArrayBlockingQueue<>(1024);
    private final java.util.concurrent.atomic.AtomicBoolean scheduled =
            new java.util.concurrent.atomic.AtomicBoolean();

    @Override
    public void onEnable() {
        if (!LeafSkinAdapter.supported()) {
            getLogger().severe("Leaf 26.3 required.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        files = new ConfigurationService(getDataFolder().toPath());
        jobs = new RequestCoordinator(8, metrics);
        running = true;
        registerCommand("skin", new CommandService(this, false));
        registerCommand("skinadmin", new CommandService(this, true));
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(menus, this);
        for (var player : Bukkit.getOnlinePlayers()) players.join(player);
        reload(null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void join(PlayerJoinEvent event) {
        players.join(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void quit(PlayerQuitEvent event) {
        menus.quit(event.getPlayer());
        players.quit(event.getPlayer());
    }

    void reload(CommandSender sender) {
        if (loading || !editing.isEmpty() || overloaded()) {
            tell(sender, "BUSY", "");
            return;
        }
        loading = true;
        var previous = config;
        if (!jobs.submit(
                () -> {
                    JdbcRepository db = null;
                    NetworkProvider network = null;
                    try {
                        Config next = files.load(previous);
                        if (previous != null) {
                            var list = runtime.db().names();
                            main(
                                    () -> {
                                        if (sender != null && !authorized(sender, "reload")) {
                                            loading = false;
                                            tell(sender, "DENIED", "");
                                            return;
                                        }
                                        players.invalidate();
                                        config = next;
                                        names = list;
                                        menus.closeAll();
                                        loading = false;
                                        tell(sender, "reload", "");
                                    });
                            return;
                        }
                        var validator = TextureValidator.production();
                        db =
                                new JdbcRepository(
                                        getDataFolder().toPath(), next.infra(), validator, metrics);
                        var list = db.names();
                        network = new NetworkProvider(next.infra(), validator);
                        var loaded = db;
                        var http = network;
                        if (!handoff(
                                () -> {
                                    jobs.close();
                                    jobs = new RequestCoordinator(next.infra().jobs(), metrics);
                                    var resolver =
                                            new SkinResolver(
                                                    next.infra(),
                                                    loaded,
                                                    http,
                                                    jobs,
                                                    metrics,
                                                    System::currentTimeMillis);
                                    runtime =
                                            new Services(
                                                    loaded,
                                                    http,
                                                    resolver,
                                                    new SkinService(validator, resolver));
                                    config = next;
                                    names = list;
                                    loading = false;
                                    tell(sender, "reload", "");
                                    for (var p : Bukkit.getOnlinePlayers())
                                        players.request(
                                                p, null, SkinApplicationService.Action.JOIN, null);
                                },
                                () -> {
                                    try {
                                        http.close();
                                    } catch (Exception ignored) {
                                    }
                                    loaded.close();
                                })) {
                            http.close();
                            loaded.close();
                        }
                    } catch (Exception e) {
                        if (db != null) db.close();
                        if (!running) JdbcRepository.releaseDrivers();
                        if (network != null)
                            try {
                                network.close();
                            } catch (Exception ignored) {
                            }
                        main(
                                () -> {
                                    getLogger()
                                            .warning(
                                                    "Configuration or storage unavailable ("
                                                            + e.getClass().getSimpleName()
                                                            + "). Check settings and restart-only"
                                                            + " fields.");
                                    loading = false;
                                    tell(sender, "config", "");
                                });
                    }
                })) {
            loading = false;
            tell(sender, "BUSY", "");
        }
    }

    private final java.util.concurrent.atomic.AtomicReference<Runnable> startupCleanup =
            new java.util.concurrent.atomic.AtomicReference<>();

    private boolean handoff(Runnable activate, Runnable cleanup) {
        startupCleanup.set(cleanup);
        if (!running) return !startupCleanup.compareAndSet(cleanup, null);
        main(
                () -> {
                    if (startupCleanup.compareAndSet(cleanup, null)) activate.run();
                });
        return true;
    }

    // The admission counter bounds queued callbacks including delayed retries.
    boolean overloaded() {
        return callbacks.get() >= 512;
    }

    void main(Runnable task) {
        if (!running) return;
        if (callbacks.incrementAndGet() > 1024) {
            callbacks.decrementAndGet();
            metrics.rejected.increment();
            return;
        }
        inbox.add(task);
        scheduleDrain();
    }

    private void scheduleDrain() {
        if (!running || !scheduled.compareAndSet(false, true)) return;
        try {
            Bukkit.getScheduler().runTask(this, this::drain);
        } catch (RuntimeException e) {
            scheduled.set(false);
        }
    }

    private void drain() {
        for (int i = 0; running && i < 8; i++) {
            var callback = inbox.poll();
            if (callback == null) break;
            callbacks.decrementAndGet();
            try {
                callback.run();
            } catch (RuntimeException e) {
                error(null, e);
            }
        }
        scheduled.set(false);
        if (!inbox.isEmpty()) scheduleDrain();
    }

    boolean later(Runnable task, long delay) {
        if (!running) return false;
        if (callbacks.incrementAndGet() > 1024) {
            callbacks.decrementAndGet();
            metrics.rejected.increment();
            return false;
        }
        try {
            Bukkit.getScheduler()
                    .runTaskLater(
                            this,
                            () -> {
                                if (!running) {
                                    callbacks.decrementAndGet();
                                    return;
                                }
                                // Keep the reserved callback slot until drain() consumes this task.
                                inbox.add(task);
                                scheduleDrain();
                            },
                            delay);
            return true;
        } catch (RuntimeException e) {
            callbacks.decrementAndGet();
            metrics.rejected.increment();
            return false;
        }
    }

    void tell(CommandSender sender, String key, String value) {
        if (sender == null || sender instanceof Player p && !p.isConnected()) return;
        Component message =
                config == null
                        ? Component.text("LeafSkins is unavailable. Check startup configuration.")
                        : config.message(key, value);
        ((net.kyori.adventure.audience.Audience) sender).sendMessage(message);
    }

    void error(CommandSender sender, Throwable error) {
        var category = Failure.classify(error);
        metrics.failures.increment();
        if (config != null && config.debug() && (metrics.failures.sum() & 63) == 1)
            getLogger().info("Operation failed [" + category.name() + "]");
        tell(sender, category.name(), "");
    }

    private final Set<String> editing = new HashSet<>();

    boolean editing(Source source) {
        return source != null && source.named() && editing.contains(source.value());
    }

    private static boolean authorized(CommandSender sender, String verb) {
        return (!(sender instanceof Player p)
                        || p.isConnected() && Bukkit.getPlayer(p.getUniqueId()) == p)
                && sender.hasPermission("leafskins.admin." + verb);
    }

    void edit(CommandSender sender, String name, Source src) {
        String verb = src == null ? "delete" : "create";
        if (!authorized(sender, verb)) throw new Failure(DENIED);
        if (loading || editing(src) || editing.size() >= 64 || overloaded() || !editing.add(name))
            throw new Failure(BUSY);
        var snapshot = config;
        long catalog = catalogRevision;
        var rt = runtime;
        boolean access = sender.hasPermission("leafskins.protected");
        Consumer<Texture> persist =
                texture -> {
                    if (snapshot != config || !running) {
                        editing.remove(name);
                        return;
                    }
                    try {
                        if (!authorized(sender, verb)) throw new Failure(DENIED);
                        if (src != null) {
                            if (src.named()
                                    && (catalog != catalogRevision
                                            || !name.equals(src.value()) && editing(src)))
                                throw new Failure(BUSY);
                            snapshot.allow(
                                    src, texture, sender.hasPermission("leafskins.protected"));
                        }
                    } catch (RuntimeException e) {
                        editing.remove(name);
                        error(sender, e);
                        return;
                    }
                    if (!jobs.serial(
                            () -> {
                                try {
                                    var list = rt.db().define(name, texture);
                                    main(
                                            () -> {
                                                editing.remove(name);
                                                catalogRevision++;
                                                names = list;
                                                menus.closeAll();
                                                tell(sender, "saved", name);
                                            });
                                } catch (RuntimeException e) {
                                    main(
                                            () -> {
                                                editing.remove(name);
                                                error(sender, e);
                                            });
                                }
                            })) {
                        editing.remove(name);
                        tell(sender, "BUSY", "");
                    }
                };
        if (src == null) {
            persist.accept(null);
            return;
        }
        if (!jobs.submit(
                () -> {
                    try {
                        var t =
                                rt.skins()
                                        .resolve(
                                                snapshot,
                                                src,
                                                false,
                                                access,
                                                Deadline.after(snapshot.infra().deadline()));
                        main(() -> persist.accept(t));
                    } catch (RuntimeException e) {
                        main(
                                () -> {
                                    editing.remove(name);
                                    error(sender, e);
                                });
                    }
                })) {
            editing.remove(name);
            throw new Failure(BUSY);
        }
    }

    void invalidate(CommandSender sender, Source src) {
        if (overloaded()) throw new Failure(BUSY);
        var rt = runtime;
        if (!jobs.submit(
                () -> {
                    try {
                        rt.resolver.invalidate(src);
                        main(() -> tell(sender, "done", ""));
                    } catch (RuntimeException e) {
                        main(() -> error(sender, e));
                    }
                })) throw new Failure(BUSY);
    }

    String stats() {
        return metrics.summary()
                + " flights="
                + runtime.resolver.active()
                + jobs.status()
                + " callbacks="
                + callbacks.get();
    }

    @Override
    public void onDisable() {
        running = false;
        menus.closeAll();
        players.clear();
        inbox.clear();
        if (jobs == null) return;
        jobs.close();
        var cleanup = startupCleanup.getAndSet(null);
        var services = runtime;
        Thread.ofVirtual()
                .name("leafskins-close")
                .start(
                        () -> {
                            try {
                                jobs.drain();
                                if (cleanup != null) cleanup.run();
                                if (services != null) services.close();
                            } finally {
                                JdbcRepository.releaseDrivers();
                            }
                        });
    }
}
