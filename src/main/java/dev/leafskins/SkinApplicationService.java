package dev.leafskins;

import static dev.leafskins.Failure.Kind.*;

import dev.leafskins.ConfigurationService.Config;
import dev.leafskins.PlayerSkinSession.Token;
import dev.leafskins.SkinRepository.Preference;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.*;

final class SkinApplicationService {
    enum Action {
        JOIN,
        SELECT,
        REFRESH,
        RESET,
        GUI,
        RANDOM,
        ADMIN_SET,
        ADMIN_RESET;

        boolean selects() {
            return this == SELECT || this == GUI || this == RANDOM || this == ADMIN_SET;
        }
    }

    private record Request(
            Player target, CommandSender sender, Action action, Source source, long catalog) {
        boolean protectedAccess() {
            return target.hasPermission("leafskins.protected")
                    || sender != null
                            && sender != target
                            && sender.hasPermission("leafskins.protected");
        }

        void authorize(Config config) {
            if (!target.isConnected() || Bukkit.getPlayer(target.getUniqueId()) != target)
                throw new Failure(DENIED);
            if (action == Action.JOIN) {
                if (sender != null) throw new Failure(DENIED);
                return;
            }
            if (action == Action.ADMIN_SET || action == Action.ADMIN_RESET) {
                if (sender == null
                        || sender instanceof Player p
                                && (!p.isConnected()
                                        || Bukkit.getPlayer(p.getUniqueId()) != p
                                        || !p.canSee(target))) throw new Failure(DENIED);
            } else if (sender != target) throw new Failure(DENIED);
            String node =
                    switch (action) {
                        case GUI, SELECT -> source.permission();
                        case REFRESH -> "leafskins.refresh";
                        case RESET -> "leafskins.reset";
                        case RANDOM -> "leafskins.random";
                        case ADMIN_SET -> "leafskins.admin.set";
                        case ADMIN_RESET -> "leafskins.admin.reset";
                        case JOIN -> throw new IllegalStateException();
                    };
            if (!sender.hasPermission(node)) throw new Failure(DENIED);
            if (action == Action.GUI && (!config.gui() || !target.hasPermission("leafskins.gui")))
                throw new Failure(DENIED);
        }
    }

    private final LeafSkins plugin;
    private final LeafSkinAdapter adapter = new LeafSkinAdapter();
    private final Map<UUID, PlayerSkinSession> sessions = new HashMap<>();
    private final Set<UUID> applying = new HashSet<>();

    SkinApplicationService(LeafSkins plugin) {
        this.plugin = plugin;
    }

    void join(Player p) {
        var session = adapter.capture(p);
        var old = sessions.put(session.player, session);
        if (old != null) old.disconnect();
        if (plugin.config != null) request(p, null, Action.JOIN, null);
    }

    void quit(Player player) {
        var session = sessions.remove(player.getUniqueId());
        if (session != null) session.disconnect();
    }

    void clear() {
        sessions.values().forEach(PlayerSkinSession::disconnect);
        sessions.clear();
    }

    void invalidate() {
        sessions.values()
                .forEach(
                        s -> {
                            s.next();
                            s.cancellable = false;
                        });
    }

    String info(Player p) {
        var session = sessions.get(p.getUniqueId());
        return session == null ? "-" : session.selection;
    }

    private boolean valid(Config config, Token token) {
        var session = sessions.get(token.player());
        if (plugin.running && plugin.config == config && session != null && session.current(token))
            return true;
        plugin.metrics.discarded.increment();
        return false;
    }

    Token token(Player p) {
        var session = sessions.get(p.getUniqueId());
        if (session == null || !p.isConnected() || Bukkit.getPlayer(p.getUniqueId()) != p)
            throw new Failure(DENIED);
        return session.token();
    }

    boolean current(Token token) {
        var session = sessions.get(token.player());
        return session != null && session.current(token);
    }

    void cancelGui(Player p) {
        var session = sessions.get(p.getUniqueId());
        if (session != null && session.guiPending) {
            session.next();
            session.cancellable = false;
        }
    }

    void checkMenuSource(Player p, Source source) {
        var config = plugin.config;
        if (!config.defaults().contains(source)
                && !(source.named() && plugin.names.contains(source.value())))
            throw new Failure(MISSING);
        if (plugin.editing(source)) throw new Failure(BUSY);
        if (!p.hasPermission(source.permission())) throw new Failure(DENIED);
        config.allow(source, null, p.hasPermission("leafskins.protected"));
    }

    private void recheck(Config c, Request request, SkinService.Choice choice) {
        request.authorize(c);
        if (request.action == Action.GUI) {
            if (ClientRefreshService.containerOpen(request.target)) throw new Failure(UNSAFE);
            checkMenuSource(request.target, request.source);
        }
        Source source = choice.policySource();
        if (source != null
                && source.named()
                && request.action != Action.JOIN
                && (plugin.catalogRevision != request.catalog || plugin.editing(source)))
            throw new Failure(BUSY);
        c.allow(
                source,
                choice.texture(),
                choice.authenticatedOriginal() || request.protectedAccess());
    }

    void request(Player player, CommandSender sender, Action action, Source input) {
        LeafSkinAdapter.primary();
        var c = plugin.config;
        if (!plugin.running || c == null) throw new Failure(BUSY);
        Source source = action == Action.RANDOM ? SkinService.pick(c, true) : input;
        Failure.require(action.selects() == (source != null));
        var request = new Request(player, sender, action, source, plugin.catalogRevision);
        request.authorize(c);
        if (action == Action.GUI) checkMenuSource(player, source);
        if (plugin.editing(source)) throw new Failure(BUSY);
        var s = sessions.get(player.getUniqueId());
        if (s == null || applying.contains(s.player) || plugin.overloaded()) {
            plugin.metrics.rejected.increment();
            if (sender != null) plugin.tell(sender, "BUSY", "");
            return;
        }
        boolean admin = sender != null && sender != player;
        boolean access = request.protectedAccess();
        if (source != null) c.allow(source, null, access);
        long now = System.nanoTime();
        if (!admin && sender != null && !player.hasPermission("leafskins.bypass.cooldown")) {
            if (s.nextChange != 0
                    && s.nextChange - now > 0
                    && !((action == Action.RESET || action == Action.ADMIN_RESET)
                            && s.cancellable)) {
                plugin.tell(
                        sender, "cooldown", Long.toString((s.nextChange - now) / 1000000000L + 1));
                return;
            }
            s.nextChange = now + c.cooldown() * 1000000000L;
        }
        var token = s.next();
        s.cancellable = action.selects() || action == Action.REFRESH;
        s.guiPending = action == Action.GUI;
        s.pendingAttempt = 0;
        if (action != Action.JOIN && action != Action.GUI) {
            plugin.menus.dismiss(player);
            if (!valid(c, token)) return;
        }
        boolean online = Bukkit.getOnlineMode();
        Deadline deadline = Deadline.after(c.infra().deadline());
        var rt = plugin.runtime;
        Runnable start =
                () -> {
                    try {
                        Preference pref =
                                action == Action.JOIN || action == Action.REFRESH
                                        ? rt.db().read(s.player)
                                        : null;
                        if (!plugin.jobs.submit(
                                () -> {
                                    try {
                                        SkinService.Choice choice =
                                                action.selects()
                                                        ? new SkinService.Choice(
                                                                source,
                                                                rt.skins()
                                                                        .resolve(
                                                                                c, source, false,
                                                                                access, deadline))
                                                        : rt.skins()
                                                                .restore(
                                                                        c,
                                                                        s,
                                                                        pref,
                                                                        online,
                                                                        action == Action.REFRESH,
                                                                        access,
                                                                        deadline);
                                        deadline.left();
                                        plugin.main(() -> finish(c, token, request, choice, 0));
                                    } catch (RuntimeException e) {
                                        fail(c, token, sender, e);
                                    }
                                })) throw new Failure(BUSY);
                    } catch (RuntimeException e) {
                        fail(c, token, sender, e);
                    }
                };
        if (action == Action.JOIN || action == Action.REFRESH) {
            if (!plugin.jobs.serial(start)) {
                s.cancellable = false;
                s.pendingAttempt = -1;
                plugin.error(sender, new Failure(BUSY));
            }
        } else start.run();
    }

    private void fail(Config c, Token token, CommandSender sender, RuntimeException e) {
        plugin.main(
                () -> {
                    if (valid(c, token)) {
                        sessions.get(token.player()).cancellable = false;
                        sessions.get(token.player()).guiPending = false;
                        sessions.get(token.player()).pendingAttempt = -1;
                        plugin.error(sender, e);
                    }
                });
    }

    private void finish(
            Config c, Token token, Request request, SkinService.Choice choice, int attempt) {
        LeafSkinAdapter.primary();
        if (!valid(c, token)) return;
        // Claim this completion before any re-entrant Leaf callbacks. Only DEFER rearms it.
        var session = sessions.get(token.player());
        if (session.pendingAttempt != attempt || !applying.add(token.player())) return;
        session.pendingAttempt = -1;
        var player = request.target;
        var sender = request.sender;
        long start = System.nanoTime();
        boolean deferred = false;
        try {
            recheck(c, request, choice);
            if (adapter.apply(player, choice.texture()) == ClientRefreshService.Plan.DEFER) {
                if (attempt >= 12) throw new Failure(UNSAFE);
                deferred = plugin.later(() -> finish(c, token, request, choice, attempt + 1), 20L);
                if (!deferred) throw new Failure(BUSY);
                session.pendingAttempt = attempt + 1;
                return;
            }
            if (!valid(c, token) || !player.isConnected()) return;
            recheck(c, request, choice);
            session.selection =
                    (choice.source() == null
                                    ? "original/default"
                                    : choice.source().url() ? "url" : choice.source().key())
                            + (choice.texture() == null
                                    ? ""
                                    : " (" + choice.texture().model() + ")");
            if (request.action == Action.JOIN) return;
            var pref =
                    choice.source() == null
                            ? null
                            : new Preference(choice.source(), choice.texture());
            var db = plugin.runtime.db();
            if (!plugin.jobs.serial(
                    () -> {
                        try {
                            db.save(token.player(), pref);
                            plugin.main(
                                    () -> {
                                        if (valid(c, token)) plugin.tell(sender, "applied", "");
                                    });
                        } catch (RuntimeException e) {
                            plugin.metrics.failures.increment();
                            plugin.main(
                                    () -> {
                                        if (valid(c, token)) plugin.tell(sender, "unsaved", "");
                                    });
                        }
                    })) plugin.tell(sender, "unsaved", "");
        } catch (RuntimeException e) {
            plugin.error(sender, e);
        } finally {
            if (!deferred && session.current(token)) {
                session.cancellable = false;
                session.guiPending = false;
            }
            applying.remove(token.player());
            plugin.metrics.apply.record(start);
        }
    }
}
