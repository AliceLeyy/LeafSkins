package dev.leafskins;

import static dev.leafskins.Failure.require;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;

import org.yaml.snakeyaml.*;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.*;
import java.nio.file.*;
import java.util.*;

final class ConfigurationService {
    record Database(
            String type,
            String host,
            int port,
            String schema,
            String user,
            String passwordEnv,
            int pool) {}

    record Limits(int parallel, int perMinute) {}

    record Infrastructure(
            Database db,
            int capacity,
            int persistent,
            int ttl,
            int negative,
            int stale,
            int jobs,
            int deadline,
            int connect,
            int request,
            int retries,
            Map<String, Limits> providers,
            Set<String> hosts,
            String keyEnv) {}

    record Config(
            Infrastructure infra,
            int cooldown,
            boolean gui,
            boolean debug,
            boolean random,
            List<Source> defaults,
            Map<Source, String> defaultLabels,
            Set<String> blocked,
            Set<String> restricted,
            Map<String, String> messages) {
        void allow(Source source, Texture texture, boolean privileged) {
            var keys = new HashSet<String>();
            if (source != null) keys.add(source.key());
            if (texture != null) {
                keys.add("id:" + texture.owner());
                keys.add("user:" + texture.name());
                keys.add("hash:" + texture.hash());
            }
            if (!Collections.disjoint(blocked, keys)
                    || !privileged && !Collections.disjoint(restricted, keys))
                throw new Failure(Failure.Kind.DENIED);
        }

        Component message(String key, String value) {
            return render(messages.getOrDefault(key, "LeafSkins"), value);
        }
    }

    static Component render(String template, String value) {
        return MiniMessage.miniMessage()
                .deserialize(template, Placeholder.unparsed("value", value));
    }

    private final Path base;

    ConfigurationService(Path base) {
        this.base = base;
    }

    private record FileMap(Map<?, ?> map) {
        String str(String key) {
            if (map.get(key) instanceof String s && !s.isBlank()) return s;
            throw new IllegalArgumentException(key);
        }

        boolean flag(String key) {
            if (map.get(key) instanceof Boolean b) return b;
            throw new IllegalArgumentException(key);
        }

        int num(String key, int min, int max) {
            if (map.get(key) instanceof Integer n && n >= min && n <= max) return n;
            throw new IllegalArgumentException(key);
        }

        List<String> list(String key) {
            if (map.get(key) instanceof List<?> l && l.size() <= 512)
                return l.stream().map(String.class::cast).toList();
            throw new IllegalArgumentException(key);
        }
    }

    private FileMap read(String path) throws IOException {
        Path file = base.resolve(path);
        Files.createDirectories(file.getParent());
        if (Files.notExists(file)) {
            try (var in = ConfigurationService.class.getResourceAsStream("/" + path)) {
                Files.copy(in, file);
            }
        }
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(5);
        options.setCodePointLimit(65536);
        require(Files.size(file) <= 131072);
        try (var input = Files.newBufferedReader(file)) {
            var yaml =
                    new Yaml(
                            new SafeConstructor(options),
                            new org.yaml.snakeyaml.representer.Representer(new DumperOptions()),
                            new DumperOptions(),
                            options);
            return new FileMap(yaml.load(input));
        }
    }

    private static Set<String> policy(List<String> list) {
        var keys = new HashSet<String>();
        for (String s : list) {
            if (s.matches("hash:[a-f0-9]{40,64}")) keys.add(s);
            else keys.add(Source.input(s, Set.of()).key());
        }
        return Set.copyOf(keys);
    }

    Config load(Config previous) throws IOException {
        var c = read("config.yml");
        var d = read("storage.yml");
        var p = read("providers.yml");
        var s = read("skins.yml");
        String type = d.str("backend");
        require(Set.of("sqlite", "mariadb", "mysql").contains(type));
        require(
                d.str("host").matches("[a-zA-Z0-9.-]{1,253}")
                        && d.str("database").matches("[a-zA-Z0-9_]{1,64}"));
        var db =
                new Database(
                        type,
                        d.str("host"),
                        d.num("port", 1, 65535),
                        d.str("database"),
                        d.str("username"),
                        d.str("password-env"),
                        d.num("pool-size", 1, 16));
        var limits = new HashMap<String, Limits>();
        for (String name : List.of("mojang", "session", "image", "mineskin")) {
            limits.put(
                    name,
                    new Limits(
                            p.num(name + "-parallel", 1, 32),
                            p.num(name + "-per-minute", 1, 6000)));
        }
        var hosts = new HashSet<String>();
        p.list("image-hosts").forEach(host -> hosts.add(UrlPolicy.domain(host)));
        String env = p.str("mineskin-key-env");
        if (!p.flag("url-enabled")) hosts.clear();
        else
            require(
                    !hosts.isEmpty()
                            && System.getenv(env) != null
                            && !System.getenv(env).isBlank());
        require(
                env.matches("[a-zA-Z_][a-zA-Z0-9_]{0,127}")
                        && db.passwordEnv.matches("[a-zA-Z_][a-zA-Z0-9_]{0,127}"));
        var infra =
                new Infrastructure(
                        db,
                        c.num("cache-size", 64, 100000),
                        c.num("disk-entries", 100, 1000000),
                        c.num("ttl-seconds", 10, 604800),
                        c.num("negative-seconds", 1, 600),
                        c.num("stale-seconds", 0, 2592000),
                        c.num("max-jobs", 8, 512),
                        p.num("deadline-ms", 1000, 60000),
                        p.num("connect-ms", 100, 10000),
                        p.num("request-ms", 250, 30000),
                        p.num("retries", 0, 3),
                        Map.copyOf(limits),
                        Set.copyOf(hosts),
                        env);
        require(infra.connect <= infra.request && infra.request <= infra.deadline);
        require(previous == null || previous.infra.equals(infra));
        String language = c.str("language");
        require(Set.of("en_US", "vi_VN").contains(language));
        Map<String, String> messages = new HashMap<>();
        var required =
                new HashSet<>(
                        List.of(
                                "help",
                                "admin",
                                "usage",
                                "player",
                                "cooldown",
                                "ready",
                                "done",
                                "saved",
                                "reload",
                                "config",
                                "list",
                                "title",
                                "info",
                                "empty",
                                "unsaved",
                                "applied"));
        for (var k : Failure.Kind.values()) required.add(k.name());
        for (String lang : List.of("en_US", "vi_VN")) {
            String path = "messages/" + lang + ".yml";
            var file = read(path);
            // Old installations keep their titles and overrides without a file rewrite.
            FileMap bundled;
            try (var input = ConfigurationService.class.getResourceAsStream("/" + path)) {
                bundled =
                        new FileMap(new Yaml(new SafeConstructor(new LoaderOptions())).load(input));
            }
            var keys = new HashSet<>(required);
            for (Object key : bundled.map.keySet())
                if (key instanceof String k && k.startsWith("gui-")) keys.add(k);
            for (String key : keys) {
                String template =
                        key.startsWith("gui-") && !file.map.containsKey(key)
                                ? bundled.str(key)
                                : file.str(key);
                require(template.length() < 4096);
                MiniMessage.builder()
                        .strict(true)
                        .build()
                        .deserialize(template, Placeholder.unparsed("value", ""));
                if (language.equals(lang)) messages.put(key, template);
            }
        }
        var labels = s.list("defaults");
        require(labels.size() <= 18);
        var defaults = labels.stream().map(v -> Source.input(v, Set.of())).toList();
        var display = new HashMap<Source, String>();
        for (int i = 0; i < defaults.size(); i++)
            display.putIfAbsent(defaults.get(i), labels.get(i));
        return new Config(
                infra,
                c.num("cooldown-seconds", 0, 86400),
                c.flag("gui"),
                c.flag("debug"),
                s.flag("random-default"),
                defaults,
                Map.copyOf(display),
                policy(s.list("blacklist")),
                policy(s.list("protected")),
                Map.copyOf(messages));
    }
}
