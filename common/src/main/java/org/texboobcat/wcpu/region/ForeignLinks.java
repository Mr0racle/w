package org.texboobcat.wcpu.region;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

// Observer only: counts which region reached into which other region, and how. Nothing here
// changes behaviour. It tells which interactions are common enough to deserve a message queue
// between regions instead of a refusal. Region ids are not stable across merges and splits, so
// the numbers describe the current layout and are reset with the other access counters.
//
// Contains no Minecraft types.
public final class ForeignLinks {

    public enum Kind {
        BLOCK_ENTITY("block entity"),
        ENTITY_SECTION("entity list"),
        MESSAGE("message");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return this.label;
        }
    }

    private static final Map<Key, LongAdder> COUNTS = new ConcurrentHashMap<>();

    private record Key(int from, int to, Kind kind) {
    }

    private ForeignLinks() {
    }

    public static void record(int fromRegion, int toRegion, Kind kind) {
        COUNTS.computeIfAbsent(new Key(fromRegion, toRegion, kind), key -> new LongAdder())
            .increment();
    }

    /** The busiest links, most first, as "#from -> #to kind count". */
    public static List<String> top(int limit) {
        List<Map.Entry<Key, LongAdder>> entries = new ArrayList<>(COUNTS.entrySet());
        entries.sort((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()));
        List<String> lines = new ArrayList<>();
        for (Map.Entry<Key, LongAdder> entry : entries.subList(0, Math.min(limit, entries.size()))) {
            Key key = entry.getKey();
            lines.add("#" + key.from() + " -> #" + key.to() + " " + key.kind().label() + " "
                + entry.getValue().sum());
        }
        return lines;
    }

    public static int distinctLinks() {
        return COUNTS.size();
    }

    public static void reset() {
        COUNTS.clear();
    }
}
