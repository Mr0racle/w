package org.texboobcat.wcpu;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

// Special rules: deep, per-mod changes that are never on by default. Each rule is switched on by
// an admin (/wcpu special enable <id>) and stored in config/wcpu-special-rules.properties.
//
// The file is read before the game loads any classes, because a rule that carries mixins is applied
// while the target class loads; switching it therefore takes effect after a restart. The mixins of
// every rule ship inside the mod but are skipped until their rule is on.
public final class SpecialRules {

    public static final String FILE_NAME = "wcpu-special-rules.properties";

    // A rule: its id, the mod it is about, what it does, and the mixin classes it brings
    // (simple class names inside org.texboobcat.wcpu.neoforge.mixin.special).
    public record Rule(String id, String mod, String description, List<String> mixins) {
    }

    public static final String CHAIN_CONVEYOR_ID = "create-chain-conveyor";

    public static final String SABLE_COLLIDERS_ID = "sable-colliders";
    public static final String SABLE_INDEX_ID = "sable-index";
    public static final String SABLE_PLOT_GUARD_ID = "sable-plot-guard";
    public static final String REGION_SPLIT_ID = "region-split";

    private static final List<Rule> RULES = List.of(
        new Rule(CHAIN_CONVEYOR_ID, "create",
            "Chain conveyors tick on their own region and hand packages and routes to a conveyor in another "
                + "region through that conveyor's inbox, instead of all running on the main thread.",
            List.of("ChainConveyorInboxMixin")),
        new Rule(SABLE_COLLIDERS_ID, "sable",
            "Block changes made by region workers update Sable's colliders on the main thread instead, merged "
                + "per position and limited per tick, so workers do not call Sable's physics at the same time "
                + "and a big build or explosion is spread over several ticks.",
            List.of("SableBlockChangeQueueMixin", "SableBlockChangeDrainMixin")),
        new Rule(SABLE_INDEX_ID, "sable",
            "Entity queries ask Sable which sub-levels intersect a box by testing every sub-level; this keeps "
                + "a grid of them, rebuilt after each tick, so the query only looks at the sub-levels near the "
                + "box. The answer is the same, and it matters with hundreds of small sub-levels.",
            List.of("SableSubLevelIndexMixin")),
        new Rule(SABLE_PLOT_GUARD_ID, "sable",
            "A chunk request inside Sable's plot grid that no sub-level owns is answered with an empty "
                + "chunk instead of generating one. Stops a mod that asks about a sub-level's local position "
                + "as if it were in the world from crashing the server; the first request is logged with "
                + "the code that made it.",
            List.of("SablePlotGuardMixin")),
        new Rule(REGION_SPLIT_ID, "wcpu",
            "A region that stays far heavier than the rest is cut in two along its quietest line, so a second "
                + "worker can run the other half. The halves sit side by side with no buffer between them: "
                + "block writes that cross the line are handed to the main thread, and reads across it skip "
                + "what the other half is running. See /wcpu split for the cut and how often the line is crossed.",
            List.of()));

    private static final Set<String> ENABLED = ConcurrentHashMap.newKeySet();
    private static volatile Path file;

    private SpecialRules() {
    }

    public static List<Rule> all() {
        return RULES;
    }

    public static Rule find(String id) {
        for (Rule rule : RULES) {
            if (rule.id().equals(id)) {
                return rule;
            }
        }
        return null;
    }

    // Reads the switch file. Safe to call more than once; the last call wins.
    public static void load(Path configDir) {
        file = configDir.resolve(FILE_NAME);
        Properties properties = new Properties();
        if (Files.isRegularFile(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                properties.load(reader);
            } catch (IOException | IllegalArgumentException failure) {
                // An unreadable file means every rule stays off, which is the safe state.
                properties.clear();
            }
        }
        ENABLED.clear();
        for (Map.Entry<Object, Object> entry : properties.entrySet()) {
            String id = String.valueOf(entry.getKey()).trim();
            if (find(id) != null && Boolean.parseBoolean(String.valueOf(entry.getValue()).trim())) {
                ENABLED.add(id);
            }
        }
    }

    public static boolean enabled(String id) {
        return ENABLED.contains(id);
    }

    public static List<String> activeIds() {
        return new ArrayList<>(new TreeSet<>(ENABLED));
    }

    // Whether the mixin with this simple class name belongs to no rule, or to a rule that is on.
    public static boolean mixinAllowed(String simpleName) {
        for (Rule rule : RULES) {
            if (rule.mixins().contains(simpleName)) {
                return enabled(rule.id());
            }
        }
        return false;
    }

    // Switches a rule and saves the file. Returns false if the id is unknown or nothing changed.
    public static synchronized boolean setEnabled(String id, boolean on) throws IOException {
        if (find(id) == null || enabled(id) == on) {
            return false;
        }
        if (on) {
            ENABLED.add(id);
        } else {
            ENABLED.remove(id);
        }
        save();
        return true;
    }

    private static void save() throws IOException {
        Path target = file;
        if (target == null) {
            throw new IOException("special rules file is not known yet");
        }
        Properties properties = new Properties();
        for (String id : ENABLED) {
            properties.setProperty(id, "true");
        }
        Files.createDirectories(target.getParent());
        try (Writer writer = Files.newBufferedWriter(target, StandardCharsets.UTF_8)) {
            properties.store(writer, "wcpu special rules. Off unless listed here. Change with /wcpu special; "
                + "rules that carry mixins apply after a restart.");
        }
    }
}
