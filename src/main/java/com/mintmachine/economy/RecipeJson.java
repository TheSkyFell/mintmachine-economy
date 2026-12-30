package com.mintmachine.economy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Reads what a recipe takes and makes from its JSON form (the recipe's own codec, so data-pack, KubeJS and mod
 * recipes all look the same). Used where {@code getIngredients} / {@code getResultItem} miss something: fluids,
 * chances, several outputs, Create's sequenced assembly, molds and held tools that aren't used up, and machine recipes
 * that list nothing through those methods at all. Pure: everything it needs from the game comes through {@link Lookup},
 * so it is unit-tested without Minecraft.
 */
final class RecipeJson {
    private RecipeJson() {}

    /** What the reader needs to know about the game. */
    interface Lookup {
        boolean isItem(String id);

        boolean isFluid(String id);

        List<String> itemTag(String tag);

        List<String> fluidTag(String tag);
    }

    /** One output: an item (count) or a fluid (mB), already multiplied by its chance. */
    record Out(boolean fluid, String id, double amount, double chance) {}

    /** A fluid a recipe uses: any of ids, amount in mB. */
    record FluidNeed(List<String> ids, double amount) {}

    /** Item slots (each a list of items that fit) and fluids a recipe uses. */
    record Inputs(List<List<String>> slots, List<FluidNeed> fluids) {}

    static final Set<String> OUT_KEYS = Set.of("result", "results", "output", "outputs", "outputItem", "outputItems",
            "output_item", "output_items");
    private static final Set<String> META = Set.of("type", "group", "category", "processing_time", "heat_requirement",
            "experience", "cookingtime", "research", "mana", "aspects", "effects", "sequence", "transitional_item",
            "loops", "keep_held_item", "pattern", "show_notification", "neoforge:conditions", "recipe_book_tab",
            "energy", "energy_needed", "duration", "time", "sourceCost", "instability", "catalyst_block",
            // Witchery: power, timing and bookkeeping, plus fields that aren't ingredients (rituals are read on their
            // own)
            "altarPower", "altar_power", "cooking_time", "cookingTime", "jar_consumption", "extraOutput",
            "extraOutputChance", "ritual", "ritual_events", "outputEntities", "weather", "require_cat", "enchantment",
            "enchantment_level", "block_mapping", "dimensionKey", "color", "order");

    // ------------------------------------------------------------------------------------------ outputs

    static List<Out> outputs(JsonObject j, Lookup l) {
        List<Out> outs = new ArrayList<>();
        for (String k : OUT_KEYS) {
            JsonElement v = j.get(k);
            if (v == null) {
                continue;
            }
            if (v.isJsonArray()) {
                for (JsonElement e : v.getAsJsonArray()) {
                    output(e, l, outs);
                }
            } else {
                output(v, l, outs);
            }
        }
        return outs;
    }

    private static void output(JsonElement e, Lookup l, List<Out> outs) {
        if (e.isJsonPrimitive()) {
            String id = e.getAsString();
            if (l.isItem(id)) {
                outs.add(new Out(false, id, 1, 1));
            }
            return;
        }
        if (!e.isJsonObject()) {
            return;
        }
        JsonObject o = e.getAsJsonObject();
        if (o.has("item") && o.get("item").isJsonObject()) {
            JsonObject merged = o.getAsJsonObject("item").deepCopy();
            for (Map.Entry<String, JsonElement> x : o.entrySet()) {
                if (!x.getKey().equals("item")) {
                    merged.add(x.getKey(), x.getValue());
                }
            }
            o = merged;
        }
        String id = str(o, "id");
        if (id == null) {
            id = str(o, "item");
        }
        if (id == null) {
            id = str(o, "name");
        }
        if (id == null) {
            id = str(o, "fluid");
        }
        if (id == null) {
            return;
        }
        double chance = num(o, "chance", 1);
        if (o.has("amount") && l.isFluid(id)) {
            outs.add(new Out(true, id, num(o, "amount", 0) * chance, chance));
        } else if (l.isItem(id)) {
            outs.add(new Out(false, id, num(o, "count", 1) * chance, chance));
        }
    }

    // ------------------------------------------------------------------------------------------ inputs

    static boolean isFluidIngredient(JsonElement e) {
        if (e == null || !e.isJsonObject()) {
            return false;
        }
        JsonObject o = e.getAsJsonObject();
        if (!o.has("amount")) {
            return false;
        }
        String type = str(o, "type");
        return o.has("fluid") || o.has("fluids") || "neoforge:tag".equals(type) || "neoforge:single".equals(type)
                || "neoforge:components".equals(type) || "neoforge:simple".equals(type);
    }

    static FluidNeed fluidNeed(JsonObject o, Lookup l) {
        Set<String> ids = new LinkedHashSet<>();
        for (String k : new String[] {"fluid", "fluids"}) {
            JsonElement v = o.get(k);
            if (v == null) {
                continue;
            }
            if (v.isJsonPrimitive()) {
                ids.add(v.getAsString());
            } else if (v.isJsonArray()) {
                for (JsonElement x : v.getAsJsonArray()) {
                    if (x.isJsonPrimitive()) {
                        ids.add(x.getAsString());
                    }
                }
            }
        }
        String tag = str(o, "tag");
        if (tag != null) {
            ids.addAll(l.fluidTag(tag));
        }
        ids.removeIf(id -> id.substring(id.indexOf(':') + 1).contains("flowing"));
        return new FluidNeed(new ArrayList<>(ids), num(o, "amount", 0));
    }

    static boolean isItemIngredient(JsonElement e) {
        if (e == null || !e.isJsonObject() || isFluidIngredient(e)) {
            return false;
        }
        JsonObject o = e.getAsJsonObject();
        String type = str(o, "type");
        return str(o, "item") != null || str(o, "tag") != null || o.has("items") || o.has("children")
                || str(o, "block") != null || (o.has("blocks") && o.get("blocks").isJsonArray())
                || "neoforge:compound".equals(type) || "neoforge:difference".equals(type)
                || "neoforge:intersection".equals(type) || "neoforge:components".equals(type);
    }

    /** The items an item ingredient (item, tag, list, compound, NeoForge custom types, Botania blocks) accepts. */
    static List<String> items(JsonElement e, Lookup l) {
        Set<String> out = new LinkedHashSet<>();
        collect(e, l, out);
        return new ArrayList<>(out);
    }

    private static void collect(JsonElement e, Lookup l, Set<String> out) {
        if (e == null) {
            return;
        }
        if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) {
                collect(x, l, out);
            }
            return;
        }
        if (e.isJsonPrimitive()) {
            String id = e.getAsString();
            if (id.startsWith("#")) {
                out.addAll(l.itemTag(id.substring(1)));
            } else if (l.isItem(id)) {
                out.add(id);
            }
            return;
        }
        if (!e.isJsonObject()) {
            return;
        }
        JsonObject o = e.getAsJsonObject();
        String item = str(o, "item");
        if (item != null) {
            if (l.isItem(item)) {
                out.add(item);
            }
            return;
        }
        String tag = str(o, "tag");
        if (tag != null) {
            out.addAll(l.itemTag(tag));
            return;
        }
        if (o.has("items")) {
            collect(o.get("items"), l, out);
            return;
        }
        if (o.has("children")) {
            collect(o.get("children"), l, out);
            return;
        }
        String block = str(o, "block");
        if (block != null) {
            if (l.isItem(block)) {
                out.add(block);
            }
            return;
        }
        if (o.has("blocks") && o.get("blocks").isJsonArray()) {
            collect(o.get("blocks"), l, out);
            return;
        }
        if (o.has("ingredient")) {
            collect(o.get("ingredient"), l, out);
            return;
        }
        if ("neoforge:difference".equals(str(o, "type")) && o.has("base")) {
            collect(o.get("base"), l, out);
        }
    }

    /** Every item slot and fluid in a recipe's JSON, outside its outputs and bookkeeping fields. */
    static Inputs inputs(JsonObject j, Lookup l) {
        List<List<String>> slots = new ArrayList<>();
        List<FluidNeed> fluids = new ArrayList<>();
        String type = str(j, "type");
        boolean stacks = type != null && type.startsWith("witchery");
        for (Map.Entry<String, JsonElement> e : j.entrySet()) {
            String k = e.getKey();
            if (META.contains(k) || OUT_KEYS.contains(k)) {
                continue;
            }
            if (k.equals("key") && j.has("pattern") && e.getValue().isJsonObject()) {
                shaped(e.getValue().getAsJsonObject(), j.get("pattern"), l, slots);
                continue;
            }
            walk(e.getValue(), 1, l, slots, fluids, stacks);
        }
        // Witchery's distillery fills empty jars with what it makes
        int jars = (int) num(j, "jar_consumption", 0);
        if (jars > 0 && l.isItem(WITCHERY_JAR)) {
            for (int i = 0; i < jars; i++) {
                slots.add(List.of(WITCHERY_JAR));
            }
        }
        return new Inputs(slots, fluids);
    }

    static final String WITCHERY_JAR = "witchery:jar";

    /** A Witchery ritual's offerings: the items its consume_items events take. */
    static Inputs ritualInputs(JsonObject j, Lookup l) {
        List<List<String>> slots = new ArrayList<>();
        List<FluidNeed> fluids = new ArrayList<>();
        for (JsonObject ev : ritualEvents(j, ":consume_items")) {
            walk(ev.get("items"), 1, l, slots, fluids, true);
        }
        return new Inputs(slots, fluids);
    }

    /** What a Witchery ritual makes: the items its summon_item events give. */
    static List<Out> ritualOutputs(JsonObject j, Lookup l) {
        List<Out> outs = new ArrayList<>();
        for (JsonObject ev : ritualEvents(j, ":summon_item")) {
            JsonElement items = ev.get("items");
            if (items != null && items.isJsonArray()) {
                for (JsonElement e : items.getAsJsonArray()) {
                    output(e, l, outs);
                }
            }
        }
        return outs;
    }

    private static List<JsonObject> ritualEvents(JsonObject j, String typeSuffix) {
        List<JsonObject> out = new ArrayList<>();
        JsonElement evs = j.get("ritual_events");
        if (evs != null && evs.isJsonArray()) {
            for (JsonElement e : evs.getAsJsonArray()) {
                if (e.isJsonObject()) {
                    String t = str(e.getAsJsonObject(), "type");
                    if (t != null && t.endsWith(typeSuffix)) {
                        out.add(e.getAsJsonObject());
                    }
                }
            }
        }
        return out;
    }

    /** Only the fluids in a recipe's JSON (for recipes whose items come from getIngredients). */
    static List<FluidNeed> fluids(JsonObject j, Lookup l) {
        return inputs(j, l).fluids();
    }

    private static void shaped(JsonObject key, JsonElement pattern, Lookup l, List<List<String>> slots) {
        if (pattern == null || !pattern.isJsonArray()) {
            return;
        }
        Map<Character, Integer> counts = new LinkedHashMap<>();
        for (JsonElement row : pattern.getAsJsonArray()) {
            for (char c : row.getAsString().toCharArray()) {
                if (c != ' ') {
                    counts.merge(c, 1, Integer::sum);
                }
            }
        }
        counts.forEach((c, n) -> {
            JsonElement v = key.get(String.valueOf(c));
            if (v != null && v.isJsonObject() && v.getAsJsonObject().has("ingredient")) {
                v = v.getAsJsonObject().get("ingredient");
            }
            List<String> opts = items(v, l);
            if (!opts.isEmpty()) {
                for (int i = 0; i < n; i++) {
                    slots.add(opts);
                }
            }
        });
    }

    private static void walk(JsonElement v, int mult, Lookup l, List<List<String>> slots, List<FluidNeed> fluids) {
        walk(v, mult, l, slots, fluids, false);
    }

    /**
     * @param stacks also read item stacks written out as inputs ({"id": ..., "count": n}, inside "itemStack" or
     *               "item"), as Witchery's recipes do. Off for everything else: other mods use that form for outputs
     *               and containers too.
     */
    private static void walk(JsonElement v, int mult, Lookup l, List<List<String>> slots, List<FluidNeed> fluids,
            boolean stacks) {
        if (v == null || v.isJsonNull()) {
            return;
        }
        if (isFluidIngredient(v)) {
            FluidNeed f = fluidNeed(v.getAsJsonObject(), l);
            if (!f.ids().isEmpty()) {
                fluids.add(new FluidNeed(f.ids(), f.amount() * mult));
            }
            return;
        }
        if (v.isJsonObject()) {
            JsonObject o = v.getAsJsonObject();
            // A sized ingredient: {"ingredient": ..., "count": n}
            if (o.has("ingredient") && o.has("count") && o.get("count").isJsonPrimitive()
                    && (o.get("ingredient").isJsonObject() || o.get("ingredient").isJsonArray())) {
                walk(o.get("ingredient"), mult * o.get("count").getAsInt(), l, slots, fluids, stacks);
                return;
            }
            // An item stack written out as an input (Witchery): {"id": ..., "count": n}, inside "itemStack" or "item"
            if (stacks && o.has("itemStack") && o.get("itemStack").isJsonObject()) {
                walk(o.get("itemStack"), mult, l, slots, fluids, true);
                return;
            }
            if (stacks && o.has("item") && o.get("item").isJsonObject()) {
                walk(o.get("item"), mult, l, slots, fluids, true);
                return;
            }
            String stackId = str(o, "id");
            if (stacks && stackId != null && !o.has("item") && !o.has("tag") && l.isItem(stackId)) {
                int n = Math.max(1, (int) num(o, "count", 1));
                for (int i = 0; i < n * mult; i++) {
                    slots.add(List.of(stackId));
                }
                return;
            }
            if (isItemIngredient(v)) {
                List<String> opts = items(v, l);
                if (!opts.isEmpty()) {
                    for (int i = 0; i < mult; i++) {
                        slots.add(opts);
                    }
                }
                return;
            }
            for (Map.Entry<String, JsonElement> e : o.entrySet()) {
                if (!META.contains(e.getKey()) && !OUT_KEYS.contains(e.getKey())) {
                    walk(e.getValue(), mult, l, slots, fluids, stacks);
                }
            }
            return;
        }
        if (v.isJsonArray()) {
            for (JsonElement x : v.getAsJsonArray()) {
                if (x.isJsonArray()) {
                    // A list inside a list: one slot that takes any of them
                    Set<String> any = new LinkedHashSet<>();
                    for (JsonElement y : x.getAsJsonArray()) {
                        if (isItemIngredient(y)) {
                            any.addAll(items(y, l));
                        }
                    }
                    if (!any.isEmpty()) {
                        slots.add(new ArrayList<>(any));
                    }
                } else {
                    walk(x, mult, l, slots, fluids, stacks);
                }
            }
        }
    }

    /**
     * Create's sequenced assembly: the starting item, then each step's added items and fluids once per loop. A step's
     * first ingredient is the part being worked on, and a held tool that isn't used up doesn't count.
     */
    static Inputs sequenced(JsonObject j, Lookup l) {
        List<List<String>> slots = new ArrayList<>();
        List<FluidNeed> fluids = new ArrayList<>();
        List<String> start = items(j.get("ingredient"), l);
        if (!start.isEmpty()) {
            slots.add(start);
        }
        int loops = Math.max(1, (int) num(j, "loops", 1));
        JsonElement seq = j.get("sequence");
        if (seq != null && seq.isJsonArray()) {
            for (JsonElement stepEl : seq.getAsJsonArray()) {
                if (!stepEl.isJsonObject()) {
                    continue;
                }
                JsonObject step = stepEl.getAsJsonObject();
                JsonElement ings = step.get("ingredients");
                if (ings == null || !ings.isJsonArray()) {
                    continue;
                }
                boolean keepHeld = step.has("keep_held_item") && step.get("keep_held_item").getAsBoolean();
                JsonArray arr = ings.getAsJsonArray();
                for (int i = 1; i < arr.size(); i++) {
                    JsonElement a = arr.get(i);
                    if (isFluidIngredient(a)) {
                        FluidNeed f = fluidNeed(a.getAsJsonObject(), l);
                        if (!f.ids().isEmpty()) {
                            fluids.add(new FluidNeed(f.ids(), f.amount() * loops));
                        }
                    } else if (!keepHeld) {
                        List<String> opts = items(a, l);
                        if (!opts.isEmpty()) {
                            for (int n = 0; n < loops; n++) {
                                slots.add(opts);
                            }
                        }
                    }
                }
            }
        }
        return new Inputs(slots, fluids);
    }

    /** How many of the first output a sequenced assembly gives on average: the results are weighted picks. */
    static double sequencedYield(JsonObject j, Lookup l) {
        List<Out> outs = outputs(j, l);
        if (outs.isEmpty()) {
            return 0;
        }
        double total = 0;
        for (Out o : outs) {
            total += o.chance();
        }
        JsonArray res = j.has("results") && j.get("results").isJsonArray() ? j.getAsJsonArray("results") : null;
        double count = res != null && !res.isEmpty() && res.get(0).isJsonObject()
                ? num(res.get(0).getAsJsonObject(), "count", 1)
                : 1;
        return total > 0 ? count * outs.get(0).chance() / total : count;
    }

    /** Extra cost of mana (Botania), aspects (Thaumaturge) and altar power (Witchery), in spurs. */
    static double extraCost(JsonObject j, double manaValue, double aspectValue, double altarValue) {
        double extra = 0;
        for (String k : new String[] {"altarPower", "altar_power"}) {
            if (j.has(k) && j.get(k).isJsonPrimitive()) {
                extra += num(j, k, 0) * altarValue;
            }
        }
        if (j.has("mana") && j.get("mana").isJsonPrimitive()) {
            extra += j.get("mana").getAsDouble() * manaValue;
        }
        if (j.has("aspects") && j.get("aspects").isJsonArray()) {
            for (JsonElement a : j.getAsJsonArray("aspects")) {
                if (a.isJsonObject()) {
                    extra += num(a.getAsJsonObject(), "amount", 0) * aspectValue;
                }
            }
        }
        return extra;
    }

    static boolean keepsHeldItem(JsonObject j) {
        return j.has("keep_held_item") && j.get("keep_held_item").isJsonPrimitive()
                && j.get("keep_held_item").getAsBoolean();
    }

    // ------------------------------------------------------------------------------------------ helpers

    private static String str(JsonObject o, String key) {
        JsonElement v = o.get(key);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString() ? v.getAsString() : null;
    }

    private static double num(JsonObject o, String key, double fallback) {
        JsonElement v = o.get(key);
        if (v == null || !v.isJsonPrimitive()) {
            return fallback;
        }
        try {
            return v.getAsDouble();
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
