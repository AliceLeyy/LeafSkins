package dev.leafskins;

import java.util.*;

interface SkinRepository extends AutoCloseable {
    record Cached(Texture texture, long fresh, long expires) {}

    record Preference(Source source, Texture texture) {}

    Cached lookup(String key);

    void cache(String key, Cached data);

    void invalidate(String key);

    Texture named(String name);

    List<String> names();

    List<String> define(String name, Texture texture);

    Preference read(UUID player);

    void save(UUID player, Preference preference);

    @Override
    void close();
}
