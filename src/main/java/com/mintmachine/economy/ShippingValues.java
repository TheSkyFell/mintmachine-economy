package com.mintmachine.economy;

import java.io.Reader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;

import net.minecraft.core.HolderSet;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import tfar.shippingbin.ShippingBin;

/**
 * Gives every item a Numismatics sell price in the Shipping Bin (port of shipping_values.js).
 * <ol>
 * <li>Metals and gems get set values (the materials setting); specific items and tags get a base value that is a
 * ceiling (the base setting): a cheaper real recipe undercuts it.</li>
 * <li>Everything else is priced from its cheapest recipe, machines included: the ingredients' value plus a markup for
 * every step. Recipes are read whole ({@link RecipeJson}): fluids (valued per mB), chances, several outputs, sequenced
 * assembly, molds and held tools that aren't used up, mana and aspects. Storage blocks and their contents are always
 * worth exactly the same, and pay out the same.</li>
 * <li>Something that turns in one step into a set-price metal or gem is worth at least that (crushed ore, molten
 * metal), so it never sells for a fraction of what it makes.</li>
 * <li>Anything still unpriced gets a guess from its in-game rarity (moved up for unstackable items and boss drops),
 * only at the head of each blocked chain, raised to what it turns into; an item sharing a material tag with a priced
 * one takes that price instead. Mystical Agriculture essence recipes only price what nothing else can.</li>
 * <li>Rechiseled and Chipped variants sell for the same as the block they're chiseled from.</li>
 * <li>Nothing pays more than half of what a villager charges for it.</li>
 * <li>Things that don't stack and are worth less than 1 spur (minus the rounding margin) aren't bought: one of them
 * would pay a whole spur. They keep their value for pricing what's made from them.</li>
 * </ol>
 * Worked out when a world has loaded, saved to config/mintmachine_economy/shipping_prices.json, and served to the
 * Shipping Bin by {@link ShippingPack}. Values are in spurs. {@link PriceSync} sends them to players.
 * <p>
 * The same mods and settings always give the same prices, in single player and on a dedicated server: recipes, items
 * and tags are read in id order, the sample villagers' trades are rolled from fixed seeds, and Brewin' and Chewin'
 * keg results are looked up the same way on both ({@link KegResults}).
 */
final class ShippingValues {
    static final String LOG = "[shipping_values] ";
    /** Bump when the calculation changes, so saved prices are worked out again. */
    private static final String VERSION = "java-5";
    private static final List<String> RARITIES = List.of("COMMON", "UNCOMMON", "RARE", "EPIC");

    static void onServerStarted(ServerStartedEvent event) {
        try {
            new ShippingValues(event.getServer()).run();
        } catch (Exception | LinkageError e) {
            MintMachineEconomy.LOG.error(LOG + "Could not work out Shipping Bin prices", e);
        }
        try {
            if (!((Object) ShippingBin.getTradeManager() instanceof IndexedInputs)) {
                MintMachineEconomy.LOG.warn(LOG + "The Shipping Bin's item check could not be sped up (a Shipping "
                        + "Bin update?). It tests every trade for each slot an item is offered to, so filling a bin "
                        + "costs more server time.");
            }
        } catch (RuntimeException | LinkageError e) {
            // no trade list to look at: nothing to report
        }
        // The market's prices come from these, so its stock is worked out right after
        Market.rebuild(event.getServer());
    }

    private static void log(String msg) {
        MintMachineEconomy.LOG.info(LOG + msg);
    }

    // ------------------------------------------------------------------------------------------ state

    private final MinecraftServer server;
    private final EconomySettings s;
    private final RegistryAccess access;
    private final Map<String, Integer> problems = new LinkedHashMap<>();

    private final List<String> allIds = new ArrayList<>();
    private final Set<String> exists = new HashSet<>();
    private final Set<String> excluded = new LinkedHashSet<>();
    private final Map<String, Double> value = new HashMap<>();
    private final Set<String> fixed = new HashSet<>();
    private final Map<String, String> source = new HashMap<>();
    private final Map<String, Integer> maxStackCache = new HashMap<>();
    private final Set<String> fluidIds = new HashSet<>();
    /** What an item leaves behind when used in a recipe (a water bucket leaves a bucket). */
    private final Map<String, String> remainder = new HashMap<>();
    private final Set<String> containers = new HashSet<>();
    /** Base values from the "base" setting (not metals and gems): a cheaper recipe may undercut them. */
    private final Set<String> lowerable = new HashSet<>();
    private final Set<String> notBase = new HashSet<>();
    private final Map<String, List<Rec>> onlyOf = new HashMap<>();
    /** Least an item (or "root:" + a storage group's root, per unit of the root) is worth: what it turns into. */
    private final Map<String, Double> floor = new HashMap<>();
    private final Map<String, String> floorVia = new HashMap<>();
    /** Items sharing a material tag (c:ingots/brass ...): interchangeable in recipes, so worth the same. */
    private final Map<String, Set<String>> siblings = new HashMap<>();

    private final List<Rec> recipes = new ArrayList<>();
    private final Map<String, List<Integer>> usedBy = new HashMap<>();
    private final Set<String> craftable = new HashSet<>();

    private record Link(String p, double f) {}

    private record Root(String root, double f) {}

    private final Map<String, Link> parent = new LinkedHashMap<>();
    private final Map<String, List<String>> groupMembers = new LinkedHashMap<>();
    private final Map<String, Double> factor = new HashMap<>();

    private final Set<String> bossDrops = new LinkedHashSet<>();
    private final Map<String, Double> villagerUnit = new LinkedHashMap<>();
    /** Boosted items that were priced from their recipe instead (worth more than their boosted base value). */
    private final Set<String> noBoost = new HashSet<>();

    /**
     * A recipe as the calculation sees it: each ingredient is the list of items that can fill it. out is an item id,
     * or "fluid:" + a fluid id (valued per mB). count is how many it makes on average (chances included).
     */
    private static final class Rec {
        final String id;
        final String type;
        final boolean primary;
        final String out;
        final double count;
        final List<List<String>> ings;
        boolean cooking;
        List<RecipeJson.FluidNeed> fluids = List.of();
        /** Containers it gives back besides its output (a bowl or bucket), with counts. */
        Map<String, Double> byproducts = Map.of();
        /** Mana and aspects, in spurs. */
        double extra;
        /** Uses Mystical Agriculture essence: prices only what nothing else can. */
        boolean lastResort;

        Rec(String id, String type, boolean primary, String out, double count, List<List<String>> ings) {
            this.id = id;
            this.type = type;
            this.primary = primary;
            this.out = out;
            this.count = count;
            this.ings = ings;
        }
    }

    /** One sale: count items for coinCount of coin. */
    record Sale(int count, String coin, int coinCount) {
        double payout() {
            return (double) Coins.valueOf(coin) * coinCount / count;
        }
    }

    private ShippingValues(MinecraftServer server) {
        this.server = server;
        this.s = EconomySettings.get();
        this.access = server.registryAccess();
    }

    @FunctionalInterface
    private interface Step<T> {
        T run() throws Exception;
    }

    /** Runs one step; if it fails, notes the problem for the log instead of stopping everything. */
    private <T> T attempt(String step, Step<T> fn) {
        try {
            return fn.run();
        } catch (Exception | LinkageError e) {
            String key = step + ": " + e;
            if (problems.containsKey(key)) {
                problems.merge(key, 1, Integer::sum);
            } else if (problems.size() < 12) {
                problems.put(key, 1);
            }
            return null;
        }
    }

    // ------------------------------------------------------------------------------------------ helpers

    private static String idOf(Item item) {
        return Coins.idOf(item);
    }

    private static Item item(String id) {
        return BuiltInRegistries.ITEM.get(ResourceLocation.parse(id));
    }

    private static String ns(String id) {
        int i = id.indexOf(':');
        return i < 0 ? id : id.substring(0, i);
    }

    private static String path(String id) {
        int i = id.indexOf(':');
        if (i < 0) {
            return "";
        }
        int j = id.indexOf(':', i + 1);
        return j < 0 ? id.substring(i + 1) : id.substring(i + 1, j);
    }

    /** Like JavaScript's text.replace(find, with): the first occurrence only. */
    private static String replaceFirst(String text, String find, String with) {
        int i = text.indexOf(find);
        return i < 0 ? text : text.substring(0, i) + with + text.substring(i + find.length());
    }

    /** A number the way JavaScript prints it (8, not 8.0). */
    static String jsNum(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) {
            return Long.toString((long) v);
        }
        return Double.toString(v);
    }

    private List<String> tagItems(String tag) {
        List<String> out = new ArrayList<>();
        ResourceLocation rl = ResourceLocation.tryParse(tag);
        if (rl == null) {
            return out;
        }
        Optional<HolderSet.Named<Item>> named = BuiltInRegistries.ITEM.getTag(TagKey.create(Registries.ITEM, rl));
        if (named.isEmpty()) {
            return out;
        }
        HolderSet.Named<Item> set = named.get();
        for (int i = 0; i < set.size(); i++) {
            out.add(idOf(set.get(i).value()));
        }
        return out;
    }

    private int maxStackOf(String id) {
        return maxStackCache.computeIfAbsent(id, k -> {
            Integer max = attempt("stack size", () -> new ItemStack(item(k)).getMaxStackSize());
            return max == null || max == 0 ? 64 : max;
        });
    }

    private List<String> itemsOf(Ingredient ing) {
        ItemStack[] stacks = attempt("ingredient items", ing::getItems);
        if (stacks == null) {
            return List.of();
        }
        LinkedHashSet<String> items = new LinkedHashSet<>();
        for (ItemStack st : stacks) {
            String id = attempt("ingredient item id", () -> idOf(st.getItem()));
            if (id != null) {
                items.add(id);
            }
        }
        return new ArrayList<>(items);
    }

    private Root find(String id) {
        double f = 1;
        String cur = id;
        Link l;
        while ((l = parent.get(cur)) != null) {
            f *= l.f;
            cur = l.p;
        }
        return new Root(cur, f);
    }

    private List<String> membersOf(String id) {
        List<String> m = groupMembers.get(find(id).root);
        return m != null ? m : List.of(id);
    }

    private String describeRatio(String m, String anchor) {
        double ratio = factor.get(m) / factor.get(anchor);
        return ratio >= 1
                ? "equal to " + Math.round(ratio) + " " + anchor
                : "1/" + Math.round(1 / ratio) + " of " + anchor;
    }

    private Set<String> snapshot() {
        return new HashSet<>(value.keySet());
    }

    // ------------------------------------------------------------------------------------------ the run

    private void run() {
        long started = System.currentTimeMillis();

        // ---- Skip the whole calculation if nothing it depends on has changed since last time ----
        String modList = Objects.requireNonNullElse(attempt("mod list", () -> ModList.get().getMods().stream()
                .map(m -> m.getModId() + "@" + m.getVersion())
                .sorted()
                .collect(Collectors.joining(","))), "");
        String itemSig = Objects.requireNonNullElse(attempt("item list", () -> {
            int sum = 0;
            for (ResourceLocation key : BuiltInRegistries.ITEM.keySet()) {
                sum += key.hashCode();
            }
            return BuiltInRegistries.ITEM.keySet().size() + "/" + sum;
        }), String.valueOf(BuiltInRegistries.ITEM.size()));
        // In id order, so the cheapest-recipe search and its tie-breaks don't depend on the order recipes loaded in
        List<RecipeHolder<?>> holders = new ArrayList<>(server.getRecipeManager().getRecipes());
        holders.sort(Comparator.comparing(h -> h.id().toString()));
        String recipeSig = Objects.requireNonNullElse(attempt("recipe list", () -> {
            int sum = 0;
            for (RecipeHolder<?> h : holders) {
                sum += h.id().hashCode();
            }
            return holders.size() + "/" + sum;
        }), "");
        log("Checking for changes: " + itemSig.split("/")[0] + " items, "
                + (recipeSig.isEmpty() ? "?" : recipeSig.split("/")[0]) + " recipes, "
                + (modList.isEmpty() ? "?" : String.valueOf(modList.split(",").length)) + " mods");
        String settingsPrint = "[" + VERSION + "," + s.shippingFingerprint + ",curve=" + s.curve
                + ",scale=" + s.scale + ",vc=" + s.villagerCurrencySpursPerEmerald + "]";
        String fingerprint = settingsPrint + "|items:" + itemSig + "|recipes:" + recipeSig + "|mods:" + modList;

        JsonObject cached = PriceCache.read();
        boolean same = cached != null && !s.forceReprice && cached.has("fingerprint") && cached.has("trades")
                && fingerprint.equals(cached.get("fingerprint").getAsString());
        if (same) {
            // Saved prices for items that no longer exist (a mod was removed) mean the file is out of date
            int gone = 0;
            for (String id : cached.getAsJsonObject("trades").keySet()) {
                ResourceLocation rl = ResourceLocation.tryParse(id);
                if (rl == null || !BuiltInRegistries.ITEM.containsKey(rl)) {
                    gone++;
                }
            }
            if (gone > 0) {
                log(gone + " saved prices are for items that no longer exist (a mod was removed); working prices "
                        + "out again.");
                same = false;
            }
        }
        if (same) {
            JsonObject savedTrades = cached.getAsJsonObject("trades");
            PriceSync.setPrices(server, savedTrades);
            Integer liveNow = attempt("live trade count", () -> ShippingBin.getTradeManager().getTrades().size());
            if (liveNow == null || liveNow == savedTrades.size()) {
                log(VERSION + " | Nothing changed since prices were last worked out; using the " + savedTrades.size()
                        + " saved prices (" + (System.currentTimeMillis() - started) + " ms).");
                return;
            }
            log("The Shipping Bin has " + liveNow + " trades loaded but " + savedTrades.size()
                    + " are saved; applying the saved prices.");
            applyOrReload(savedTrades, true);
            return;
        }

        // ----- All items -----
        for (ResourceLocation key : BuiltInRegistries.ITEM.keySet()) {
            allIds.add(key.toString());
        }
        allIds.sort(Comparator.naturalOrder());
        exists.addAll(allIds);
        Set<String> excludeIds = new HashSet<>(s.excludeIds);
        for (String id : allIds) {
            if (excludeIds.contains(id) || s.excludeParts.stream().anyMatch(id::contains)) {
                excluded.add(id);
            }
        }

        // ----- Fluids, and what items leave behind in recipes -----
        for (ResourceLocation key : BuiltInRegistries.FLUID.keySet()) {
            fluidIds.add(key.toString());
        }
        for (String id : allIds) {
            attempt("remainder", () -> {
                Item it = item(id);
                ItemStack st = new ItemStack(it);
                if (it.hasCraftingRemainingItem(st)) {
                    ItemStack rem = it.getCraftingRemainingItem(st);
                    if (!rem.isEmpty() && rem.getItem() != it) {
                        remainder.put(id, idOf(rem.getItem()));
                        containers.add(idOf(rem.getItem()));
                    }
                }
                return null;
            });
        }
        containers.addAll(List.of("minecraft:bucket", "minecraft:bowl", "minecraft:glass_bottle"));

        // ----- Base values -----
        // Metals and gems (materials) are fixed. Specific items and #tags (base) are a ceiling: a cheaper real recipe
        // undercuts them, or the item could be made and sold at a profit.
        for (String nb : s.notBase) {
            notBase.addAll(nb.startsWith("#") ? tagItems(nb.substring(1)) : List.of(nb));
        }
        for (Map.Entry<String, Double> b : s.base) {
            int before = fixed.size();
            Set<String> was = new HashSet<>(fixed);
            if (b.getKey().startsWith("#")) {
                setTag(b.getKey().substring(1), b.getValue());
            } else {
                setBase(b.getKey(), b.getValue());
            }
            if (fixed.size() != before) {
                for (String id : fixed) {
                    if (!was.contains(id)) {
                        lowerable.add(id);
                    }
                }
            }
        }
        s.materials.forEach((m, v) -> {
            setTag("c:raw_materials/" + m, v);
            setTag("c:gems/" + m, v);
            setTag("c:dusts/" + m, v);
            setTag("c:ingots/" + m, v * 1.15);
            setTag("c:ores/" + m, v * 1.5);
        });
        if (s.materials.containsKey("coal")) {
            setBase("minecraft:coal", s.materials.get("coal"));
        }
        setTag("c:raw_materials", 2);
        setTag("c:gems", 6);
        setTag("c:ores", 3);
        int baseCount = fixed.size();
        s.fluidBase.forEach((f, v) -> {
            value.put("fluid:" + f, v);
            fixed.add("fluid:" + f);
            source.put("fluid:" + f, "base fluid");
        });

        // ----- Recipes -----
        readRecipes(holders);
        log("Read " + recipes.size() + " of " + holders.size() + " recipes");
        for (int n = 0; n < recipes.size(); n++) {
            Rec r = recipes.get(n);
            for (List<String> items : r.ings) {
                for (String id : items) {
                    usedBy.computeIfAbsent(id, k -> new ArrayList<>()).add(n);
                }
            }
            for (RecipeJson.FluidNeed f : r.fluids) {
                for (String id : f.ids()) {
                    usedBy.computeIfAbsent("fluid:" + id, k -> new ArrayList<>()).add(n);
                }
            }
        }
        for (Rec r : recipes) {
            if (r.type.equals("minecraft:crafting")) {
                craftable.add(r.out);
            }
            // Recipes made of one item only (n of it): what that item turns into bounds its guess from below
            if (!r.ings.isEmpty() && r.fluids.isEmpty() && !r.lastResort) {
                Set<String> common = new HashSet<>(r.ings.get(0));
                for (List<String> l : r.ings) {
                    common.retainAll(l);
                }
                for (String id : common) {
                    onlyOf.computeIfAbsent(id, k -> new ArrayList<>()).add(r);
                }
            }
        }

        // Cooking recipes: two or more ingredients making something edible (or tagged as food)
        Set<String> foodTagged = new HashSet<>(tagItems("c:foods"));
        Map<String, Boolean> edible = new HashMap<>();
        int cookingCount = 0;
        for (Rec r : recipes) {
            if (r.out.startsWith("fluid:")) {
                continue;
            }
            boolean food = edible.computeIfAbsent(r.out, id -> foodTagged.contains(id) || Boolean.TRUE.equals(
                    attempt("food check", () -> item(id).components().has(DataComponents.FOOD))));
            r.cooking = r.ings.size() >= 2 && food;
            if (r.cooking) {
                cookingCount++;
            }
        }

        int pairCount = buildStorageGroups();
        boostedRecipeFloors();
        Set<String> anchored = new HashSet<>(fixed);
        anchored.removeAll(lowerable);
        int floorCount = buildFloors(anchored);
        fixed.removeAll(lowerable);
        BuiltInRegistries.ITEM.getTags().forEach(pair -> {
            ResourceLocation t = pair.getFirst().location();
            HolderSet.Named<Item> set = pair.getSecond();
            if (!t.getNamespace().equals("c") || !t.getPath().contains("/") || set.size() < 2 || set.size() > 12) {
                return;
            }
            List<String> ms = new ArrayList<>();
            for (int i = 0; i < set.size(); i++) {
                ms.add(idOf(set.get(i).value()));
            }
            for (String a : ms) {
                for (String b : ms) {
                    if (!a.equals(b)) {
                        siblings.computeIfAbsent(a, k -> new TreeSet<>()).add(b);
                    }
                }
            }
        });

        // ----- Price items from their cheapest recipe -----
        // Every real recipe counts, machines included: if a machine makes something for less than crafting does, the
        // crafting price would let it be made and sold at a profit. Recipes using Mystical Agriculture essence only
        // price what nothing else can, so farming doesn't redefine what things are worth.
        Predicate<Rec> mainRecipes = r -> !r.lastResort;
        propagate(mainRecipes, id -> true);
        propagate(r -> true, id -> !value.containsKey(id));
        int recipePriced = 0;
        for (String id : allIds) {
            if (value.containsKey(id) && !fixed.contains(id) && !lowerable.contains(id)) {
                recipePriced++;
            }
        }

        // ----- Bosses and what they drop -----
        List<String> bossNames = findBossDrops();

        // ----- Guesses for what nothing can price, at the head of each blocked chain -----
        int[] fallback = new int[3]; // count, moved up a tier, raised to what it makes
        int waves = fallbackWaves(fallback);
        // Last: the cheapest real recipe wins everywhere, now that guessed ingredients have values too (metals and
        // gems keep their set prices)
        propagate(mainRecipes, id -> !fixed.contains(id));

        // ----- Hand-tuned boosts -----
        // A boost applies to the item's whole storage group (a crate of golden carrots is boosted with the carrots), so
        // the group still pays the same per unit when its trades are built
        Set<String> boosted = new HashSet<>();
        s.priceMultipliers.forEach((id, mult) -> {
            if (!value.containsKey(id) || noBoost.contains(id)) {
                return;
            }
            for (String m : membersOf(id)) {
                if (!value.containsKey(m) || !boosted.add(m)) {
                    continue;
                }
                value.put(m, value.get(m) * mult);
                String src = source.get(m);
                source.put(m, (src == null || src.isEmpty() ? "price" : src) + ", x" + jsNum(mult) + " boost"
                        + (m.equals(id) ? "" : " (with " + id + ")"));
            }
        });

        // ----- Villager prices: nothing may sell for more than villager_cap of what a villager charges -----
        int capped = readVillagerPrices();
        // What's made from a capped (or boosted) item is priced again, so it can't be made from one bought cheaply
        // from a villager and sold for more
        fixed.addAll(boosted);
        for (String id : allIds) {
            if ("capped below villager price".equals(source.get(id))) {
                fixed.add(id);
            }
        }
        propagate(mainRecipes, id -> !fixed.contains(id));

        // ----- Turn values into trades -----
        Map<String, Sale> trades = new LinkedHashMap<>();
        for (String id : allIds) {
            if (!excluded.contains(id) && value.containsKey(id)) {
                trades.put(id, buildTrade(value.get(id), maxStackOf(id)));
            }
        }
        storageGroupRates(trades);

        // Everything must still respect villager prices before chisel variants copy their block's price
        villagerUnit.forEach((id, unit) -> {
            Sale t = trades.get(id);
            if (t == null) {
                return;
            }
            double cap = unit * s.villagerCap;
            if (t.payout() > cap * 1.0001) {
                trades.put(id, buildTrade(cap, maxStackOf(id)));
                value.put(id, cap);
                source.put(id, "capped below villager price");
            }
        });

        int chiselCount = chiselVariants(trades);

        // ----- Things that don't stack and are worth less than the smallest payout -----
        // The Shipping Bin pays at least 1 spur, and an item that doesn't stack can't be sold in a batch, so one water
        // bottle (worth 0.06) or one stone sword would pay a whole spur, many times its value. Such items keep their
        // value, so whatever is made from them is still priced, but the bin doesn't buy them.
        double minPayout = 1 - s.rounding;
        List<String> unsold = new ArrayList<>();
        // not_sold: kept out of the bin the same way, still priced so what's made from them is too
        Set<String> notSold = new HashSet<>(s.notSold);
        List<String> heldBack = new ArrayList<>();
        trades.keySet().removeIf(id -> {
            if (notSold.contains(id)) {
                heldBack.add(id);
                return true;
            }
            Double v = value.get(id);
            boolean tooCheap = v != null && v < minPayout && maxStackOf(id) <= 1;
            if (tooCheap) {
                unsold.add(id);
            }
            return tooCheap;
        });

        // ----- Report -----
        problems.forEach((k, n) -> MintMachineEconomy.LOG.warn(LOG + "Problem (" + n + "x) " + k));
        log("Bosses found (" + bossNames.size() + "): " + String.join(", ", bossNames));
        log(bossDrops.size() + " items are boss drops; " + fallback[1]
                + " fallback prices were moved up a tier or more");
        log(floorCount + " floors from what things turn into; " + pairCount + " storage block pairs, " + chiselCount
                + " Rechiseled/Chipped variants matched to their block, " + cookingCount
                + " cooking recipes using the cooking markup");
        log(unsold.size() + " items that don't stack are worth under " + jsNum(minPayout)
                + " spurs, so the Shipping Bin doesn't buy them (one would pay a whole spur)"
                + (unsold.isEmpty()
                        ? ""
                        : ", for example " + String.join(", ", unsold.subList(0, Math.min(8, unsold.size())))));
        explain(trades);

        // ----- Save, and apply if anything changed -----
        JsonObject saved = new JsonObject();
        List<String> signature = new ArrayList<>();
        for (String id : allIds) {
            Sale t = trades.get(id);
            if (t == null) {
                continue;
            }
            signature.add(id + t.count + "," + t.coin + "," + t.coinCount);
            JsonArray arr = new JsonArray();
            arr.add(t.count);
            arr.add(t.coin);
            arr.add(t.coinCount);
            arr.add(Math.round(value.get(id) * 1000) / 1000.0);
            arr.add(Objects.requireNonNullElse(source.get(id), ""));
            saved.add(id, arr);
        }
        int hash = String.join(";", signature).hashCode();
        int itemHash = String.join(";", saved.keySet()).hashCode();

        Integer oldHash = cached != null && cached.has("hash") ? cached.get("hash").getAsInt() : null;
        Integer oldItemHash = cached != null && cached.has("items") ? cached.get("items").getAsInt() : null;

        Map<String, Integer> finalSources = new TreeMap<>();
        for (String id : saved.keySet()) {
            String src = Objects.requireNonNullElse(source.get(id), "");
            String kind = src.startsWith("rarity fallback") ? "rarity fallback"
                    : src.startsWith("chiseled from") ? "chisel variant"
                    : (src.contains("(packs/unpacks)") || src.startsWith("equal to ") || src.startsWith("1/"))
                    ? "storage group"
                    : src.startsWith("capped") ? "villager cap"
                    : src.equals("base material") ? "base material"
                    : src.contains("recipe") ? "recipe" : "other";
            finalSources.merge(kind, 1, Integer::sum);
        }
        log("Final price sources: " + finalSources.entrySet().stream()
                .map(e -> e.getValue() + " " + e.getKey())
                .collect(Collectors.joining(", ")));
        log(VERSION + " | Priced " + saved.size() + " items in " + (System.currentTimeMillis() - started) + " ms: "
                + baseCount + " base materials, " + recipePriced + " from recipes before guessing, "
                + finalSources.getOrDefault("rarity fallback", 0) + " rarity guesses (worked out in " + waves
                + " rounds), " + capped
                + " capped by villager prices, "
                + excluded.size() + " excluded, " + unsold.size() + " not bought (don't stack, under "
                + jsNum(minPayout) + "), " + heldBack.size() + " not sold (not_sold)");

        JsonObject file = new JsonObject();
        file.addProperty("hash", hash);
        file.addProperty("items", itemHash);
        file.addProperty("fingerprint", fingerprint);
        file.add("trades", saved);
        PriceCache.write(file);
        PriceSync.setPrices(server, saved);

        // Also compare with what the Shipping Bin actually loaded, so new items (from a newly added mod) get
        // sellable even if the saved file already looked up to date
        Integer liveCount = attempt("live trade count", () -> ShippingBin.getTradeManager().getTrades().size());
        boolean liveMatches = liveCount == null || liveCount == saved.size();
        if (!liveMatches) {
            log("The Shipping Bin has " + liveCount + " trades loaded but " + saved.size()
                    + " items are priced; updating it.");
            oldItemHash = null;
        }
        if (Objects.equals(oldHash, hash) && liveMatches) {
            log("Prices unchanged.");
            return;
        }
        applyOrReload(saved, !Objects.equals(oldItemHash, itemHash));
    }

    /**
     * Puts the prices into the Shipping Bin straight away (it keeps its trades in memory). If the list of items the
     * bin accepts can't be updated in place and needs to be, reloads the data packs instead, which rebuilds it.
     */
    private void applyOrReload(JsonObject trades, boolean itemsChanged) {
        boolean inputsUpdated = false;
        try {
            ShippingBinBridge.Result result = ShippingBinBridge.apply(trades);
            inputsUpdated = result.inputsUpdated();
            log(result.applied() + " prices applied to the Shipping Bin.");
        } catch (Exception | LinkageError e) {
            MintMachineEconomy.LOG.error(LOG + "Could not apply prices directly ({}); reloading instead.",
                    e.toString());
            itemsChanged = true;
        }
        if (itemsChanged && !inputsUpdated) {
            log("The set of sellable items changed, reloading so they can be put in the bin...");
            server.reloadResources(server.getPackRepository().getSelectedIds()).exceptionally(t -> {
                MintMachineEconomy.LOG.error(LOG + "Reload failed", t);
                return null;
            });
        }
    }

    // ------------------------------------------------------------------------------------------ base values

    private void setBase(String id, double v) {
        if (!exists.contains(id) || excluded.contains(id) || fixed.contains(id) || notBase.contains(id)) {
            return;
        }
        value.put(id, v);
        fixed.add(id);
        source.put(id, "base material");
    }

    private void setTag(String tag, double v) {
        for (String id : tagItems(tag)) {
            setBase(id, v);
        }
    }

    // ------------------------------------------------------------------------------------------ recipes

    private List<String> fluidTagIds(String tag) {
        List<String> out = new ArrayList<>();
        ResourceLocation rl = ResourceLocation.tryParse(tag);
        if (rl == null) {
            return out;
        }
        BuiltInRegistries.FLUID.getTag(TagKey.create(Registries.FLUID, rl)).ifPresent(set -> {
            for (int i = 0; i < set.size(); i++) {
                out.add(String.valueOf(BuiltInRegistries.FLUID.getKey(set.get(i).value())));
            }
        });
        return out;
    }

    private boolean skipType(String type) {
        for (String t : s.skipRecipeTypes) {
            if (t.endsWith(":") ? type.startsWith(t) : type.equals(t)) {
                return true;
            }
        }
        return false;
    }

    /** Items with a count: the ingredient's items, and how many it takes (a sized ingredient takes several). */
    private int countOf(Ingredient ing) {
        ItemStack[] stacks = attempt("ingredient items", ing::getItems);
        return stacks == null || stacks.length == 0 ? 1 : Math.max(1, stacks[0].getCount());
    }

    /**
     * Reads every recipe. Recipes that say they're "special" are read too: Create's machines, mechanical crafting and
     * sequenced assembly, Farmer's Delight cutting, Botania and others all do, so skipping them (as java-4 did) left
     * their outputs to rarity guesses. Outputs, chances, fluids and machine-only fields come from the recipe's JSON
     * form ({@link RecipeJson}); items and counts from getIngredients where it lists them.
     */
    private void readRecipes(Collection<RecipeHolder<?>> holders) {
        List<RecipeHolder<?>> smithing = new ArrayList<>();
        KegResults kegs = Objects.requireNonNullElse(
                attempt("keg pouring recipes", () -> KegResults.of(holders)), KegResults.NONE);
        RecipeJson.Lookup look = new RecipeJson.Lookup() {
            public boolean isItem(String id) {
                return exists.contains(id);
            }

            public boolean isFluid(String id) {
                return fluidIds.contains(id);
            }

            public List<String> itemTag(String tag) {
                return tagItems(tag);
            }

            public List<String> fluidTag(String tag) {
                return fluidTagIds(tag);
            }
        };
        DynamicOps<JsonElement> ops = access.createSerializationContext(
                JsonOps.INSTANCE);
        Set<String> lastResortItems = new HashSet<>();
        for (String t : s.lastResortTags) {
            lastResortItems.addAll(t.startsWith("#") ? tagItems(t.substring(1)) : List.of(t));
        }
        int skipped = 0;
        int fromJson = 0;
        for (RecipeHolder<?> h : holders) {
            Recipe<?> r = attempt("recipe", h::value);
            if (r == null) {
                continue;
            }
            if (r instanceof SmithingTransformRecipe) {
                smithing.add(h);
                continue;
            }
            ResourceLocation typeKey = attempt("recipe type", () -> BuiltInRegistries.RECIPE_TYPE.getKey(r.getType()));
            String type = typeKey == null ? "unknown" : typeKey.toString();
            if (skipType(type)) {
                skipped++;
                continue;
            }
            JsonObject j = attempt("recipe json", () -> {
                Optional<JsonElement> el = Recipe.CODEC.encodeStart(ops, r).result();
                return el.isPresent() && el.get().isJsonObject() ? el.get().getAsJsonObject() : null;
            });

            // Brewin' and Chewin' keg recipes first: their own result lookup gives nothing in single player
            ItemStack result = kegs.handles(r) ? attempt("keg result", () -> kegs.resultOf(r)) : null;
            if (result == null || result.isEmpty()) {
                result = attempt("result", () -> r.getResultItem(access));
            }
            if (result == null) {
                result = attempt("result (no registries)", () -> r.getResultItem(null));
            }
            String resultId = result == null || result.isEmpty() ? null : idOf(result.getItem());
            if (resultId != null && !exists.contains(resultId)) {
                resultId = null;
            }
            boolean ritual = type.equals("witchery:ritual") && j != null;
            List<RecipeJson.Out> outs = j == null ? List.of()
                    : ritual ? RecipeJson.ritualOutputs(j, look) : RecipeJson.outputs(j, look);
            boolean sequenced = type.equals("create:sequenced_assembly") && j != null;
            // Witchery machines and rites that make several things at once (the distillery, some cauldron crafts):
            // the cost is shared evenly between the different things made
            Map<String, Double> shared = null;
            if (resultId == null && type.startsWith("witchery:")) {
                Map<String, Double> per = new LinkedHashMap<>();
                for (RecipeJson.Out o : outs) {
                    if (!o.fluid() && !containers.contains(o.id())) {
                        per.merge(o.id(), o.amount(), Double::sum);
                    }
                }
                if (!per.isEmpty()) {
                    shared = per;
                }
            }

            // ---- what it makes
            String out;
            double count;
            if (sequenced && !outs.isEmpty()) {
                out = outs.get(0).id();
                count = RecipeJson.sequencedYield(j, look);
            } else if (resultId != null) {
                out = resultId;
                double n = 0;
                for (RecipeJson.Out o : outs) {
                    if (!o.fluid() && o.id().equals(resultId)) {
                        n += o.amount();
                    }
                }
                count = n > 0 ? n : result.getCount();
            } else if (shared != null) {
                Map.Entry<String, Double> first = shared.entrySet().iterator().next();
                out = first.getKey();
                count = first.getValue() * shared.size();
            } else if (!outs.isEmpty()) {
                RecipeJson.Out main = outs.get(0);
                boolean allFluidOrContainer = true;
                RecipeJson.Out firstFluid = null;
                for (RecipeJson.Out o : outs) {
                    if (o.fluid() && firstFluid == null) {
                        firstFluid = o;
                    }
                    if (!o.fluid() && !containers.contains(o.id())) {
                        allFluidOrContainer = false;
                    }
                }
                if (firstFluid != null && allFluidOrContainer) {
                    main = firstFluid;
                }
                out = main.fluid() ? "fluid:" + main.id() : main.id();
                count = main.amount();
            } else {
                continue;
            }
            if (count <= 0) {
                continue;
            }
            Map<String, Double> byproducts = new HashMap<>();
            for (RecipeJson.Out o : outs) {
                if (!o.fluid() && containers.contains(o.id()) && !o.id().equals(out)) {
                    byproducts.merge(o.id(), o.amount(), Double::sum);
                }
            }

            // ---- what it takes
            List<List<String>> list = new ArrayList<>();
            List<RecipeJson.FluidNeed> fluids = List.of();
            NonNullList<Ingredient> ings =
                    resultId != null && !sequenced ? attempt("ingredients", r::getIngredients) : null;
            boolean listed = false;
            if (ings != null) {
                for (Ingredient ing : ings) {
                    if (ing == null || Boolean.TRUE.equals(attempt("ingredient empty", ing::isEmpty))) {
                        continue;
                    }
                    List<String> items = itemsOf(ing);
                    if (!items.isEmpty()) {
                        int n = countOf(ing);
                        for (int k = 0; k < n; k++) {
                            list.add(items);
                        }
                        listed = true;
                    }
                }
            }
            if (sequenced) {
                RecipeJson.Inputs in = RecipeJson.sequenced(j, look);
                list = new ArrayList<>(in.slots());
                fluids = in.fluids();
            } else if (ritual) {
                RecipeJson.Inputs in = RecipeJson.ritualInputs(j, look);
                list = new ArrayList<>(in.slots());
                fluids = in.fluids();
            } else if (listed) {
                if (j != null) {
                    fluids = RecipeJson.fluids(j, look);
                    if (RecipeJson.keepsHeldItem(j) && list.size() >= 2) {
                        list.remove(list.size() - 1);
                    }
                    if (j.has("container") && j.get("container").isJsonObject()) {
                        List<String> c = RecipeJson.items(j.get("container"), look);
                        if (!c.isEmpty()) {
                            list.add(c);
                        }
                    }
                }
            } else if (j != null) {
                RecipeJson.Inputs in = RecipeJson.inputs(j, look);
                list = new ArrayList<>(in.slots());
                fluids = in.fluids();
                if (RecipeJson.keepsHeldItem(j) && list.size() >= 2) {
                    list.remove(list.size() - 1);
                }
                fromJson++;
            }
            if (type.startsWith("createmetallurgy:casting")) {
                list.removeIf(opts -> opts.stream().anyMatch(i -> i.contains("_mold")));
            }
            if (list.isEmpty() && fluids.isEmpty()) {
                continue;
            }
            // An upgrade or re-dye gives back its own input: it says nothing about what the item is worth
            final String o = out;
            if (list.stream().anyMatch(opts -> opts.contains(o))) {
                continue;
            }
            boolean lastResort = list.stream().anyMatch(opts -> opts.stream().anyMatch(lastResortItems::contains));
            double extra = j == null ? 0 : RecipeJson.extraCost(j, s.manaValue, s.aspectValue, s.altarPowerValue);
            if (shared != null && shared.size() > 1) {
                for (Map.Entry<String, Double> e : shared.entrySet()) {
                    if (list.stream().anyMatch(opts -> opts.contains(e.getKey()))) {
                        continue;
                    }
                    Rec rec = new Rec(h.id() + "#" + e.getKey(), type, !lastResort, e.getKey(),
                            e.getValue() * shared.size(), list);
                    rec.fluids = fluids;
                    rec.byproducts = byproducts;
                    rec.extra = extra;
                    rec.lastResort = lastResort;
                    recipes.add(rec);
                }
                continue;
            }
            Rec rec = new Rec(h.id().toString(), type, !lastResort, out, count, list);
            rec.fluids = fluids;
            rec.byproducts = byproducts;
            rec.extra = extra;
            rec.lastResort = lastResort;
            recipes.add(rec);
            // Witchery's oven: a chance at a second product, bottled in the jar it takes
            if (type.equals("witchery:oven") && j.has("extraOutput") && j.get("extraOutput").isJsonObject()) {
                JsonElement idEl = j.getAsJsonObject("extraOutput").get("id");
                double chance = j.has("extraOutputChance") ? j.get("extraOutputChance").getAsDouble() : 0;
                String extraId = idEl != null && idEl.isJsonPrimitive() ? idEl.getAsString() : null;
                if (extraId != null && exists.contains(extraId) && chance > 0
                        && list.stream().noneMatch(opts -> opts.contains(extraId))) {
                    Rec second = new Rec(h.id() + "#extra", type, !lastResort, extraId, chance, list);
                    second.fluids = fluids;
                    second.extra = extra;
                    second.lastResort = lastResort;
                    recipes.add(second);
                }
            }
        }
        // Smithing recipes don't list their ingredients through getIngredients, so read their fields
        for (RecipeHolder<?> h : smithing) {
            try {
                SmithingTransformRecipe st = (SmithingTransformRecipe) h.value();
                ItemStack result = st.getResultItem(access);
                if (result.isEmpty()) {
                    continue;
                }
                String out = idOf(result.getItem());
                List<List<String>> list = new ArrayList<>();
                for (Ingredient ing : new Ingredient[] {st.template, st.base, st.addition}) {
                    if (ing == null) {
                        continue;
                    }
                    List<String> items = itemsOf(ing);
                    if (!items.isEmpty()) {
                        list.add(items);
                    }
                }
                if (!list.isEmpty() && exists.contains(out) && list.stream().noneMatch(l -> l.contains(out))) {
                    recipes.add(new Rec("smithing for " + out, "minecraft:smithing", true, out,
                            Math.max(1, result.getCount()), list));
                }
            } catch (Exception ignored) {
                // skip this one
            }
        }
        log("Skipped " + skipped + " recipes of types that don't set prices; read " + fromJson
                + " from their JSON form alone");
    }

    // ------------------------------------------------------------------------------------------ storage groups

    /**
     * Things that pack and unpack into each other, like iron nugget, ingot and block. Members of a group always have
     * the same value per unit: value(member) = factor(member) x value(group). Returns how many pairs were found.
     */
    private int buildStorageGroups() {
        Map<String, Integer> unpack = new HashMap<>();
        for (Rec r : recipes) {
            if (r.type.equals("minecraft:crafting")
                    && r.ings.size() == 1
                    && r.count >= 2
                    && r.count == Math.rint(r.count)) {
                for (String block : r.ings.get(0)) {
                    unpack.put(block + ">" + r.out, (int) r.count);
                }
            }
        }
        int pairCount = 0;
        for (Rec r : recipes) {
            if (!r.type.equals("minecraft:crafting")
                    || r.count != 1.0
                    || r.ings.size() < 2
                    || excluded.contains(r.out)) {
                continue;
            }
            List<Set<String>> sets = new ArrayList<>();
            for (List<String> l : r.ings) {
                sets.add(new HashSet<>(l));
            }
            List<String> common = new ArrayList<>();
            for (String id : r.ings.get(0)) {
                if (sets.stream().allMatch(set -> set.contains(id))) {
                    common.add(id);
                }
            }
            for (String unit : common) {
                int k = r.ings.size();
                Integer up = unpack.get(r.out + ">" + unit);
                if (unit.equals(r.out) || excluded.contains(unit) || up == null || up != k) {
                    continue;
                }
                Root gu = find(unit);
                Root gb = find(r.out);
                if (gu.root.equals(gb.root)) {
                    break;
                }
                // value(block) = k x value(unit)  =>  value(rootB) = k * fu / fb x value(rootU)
                parent.put(gb.root, new Link(gu.root, k * gu.f / gb.f));
                pairCount++;
                break;
            }
        }
        for (String id : parent.keySet()) {
            Root g = find(id);
            groupMembers.computeIfAbsent(g.root, root -> new ArrayList<>(List.of(root))).add(id);
        }
        groupMembers.forEach((root, ms) -> {
            for (String m : ms) {
                factor.put(m, find(m).f);
            }
        });
        // Groups with a fixed member (like iron ingots) take their value from it
        groupMembers.forEach((root, ms) -> {
            String anchor = null;
            for (String m : ms) {
                if (fixed.contains(m)) {
                    anchor = m;
                    break;
                }
            }
            if (anchor == null) {
                return;
            }
            double rootValue = value.get(anchor) / factor.get(anchor);
            for (String m : ms) {
                if (fixed.contains(m)) {
                    continue;
                }
                value.put(m, factor.get(m) * rootValue);
                source.put(m, describeRatio(m, anchor));
                fixed.add(m);
            }
        });
        return pairCount;
    }

    // ------------------------------------------------------------------------------------------ recipe floors

    /**
     * A boosted item (price_multipliers) with a fixed base value is never worth less than its cheapest crafting
     * recipe, at the normal crafting markup. Golden apples and carrots get their base from #c:foods tags meant for
     * plain fruit and vegetables (0.1 and 0.06); x8 left a golden apple at 0.8 with 36.8 spurs of gold in it. Such an
     * item takes its recipe price instead, without the boost; its storage group (a crate of them) follows. Only
     * recipes whose ingredients are already priced count (base materials and storage groups: this runs before the
     * recipe passes), and never one that packs or unpacks the item's own group. Returns how many were raised.
     */
    private int boostedRecipeFloors() {
        Map<String, List<Rec>> byOut = new HashMap<>();
        for (Rec r : recipes) {
            if (r.primary && s.priceMultipliers.containsKey(r.out)) {
                byOut.computeIfAbsent(r.out, k -> new ArrayList<>()).add(r);
            }
        }
        int raised = 0;
        for (String id : new TreeSet<>(s.priceMultipliers.keySet())) {
            if (!fixed.contains(id) || excluded.contains(id) || !value.containsKey(id)) {
                continue;
            }
            Set<String> group = new HashSet<>(membersOf(id));
            Rec best = null;
            double bestCost = 0;
            for (Rec r : byOut.getOrDefault(id, List.of())) {
                double total = 0;
                boolean ok = true;
                for (List<String> ing : r.ings) {
                    double cheapest = -1;
                    for (String item : ing) {
                        if (group.contains(item)) {
                            ok = false;
                            break;
                        }
                        Double v = value.get(item);
                        if (v != null && (cheapest < 0 || v < cheapest)) {
                            cheapest = v;
                        }
                    }
                    if (!ok || cheapest < 0) {
                        ok = false;
                        break;
                    }
                    total += cheapest;
                }
                if (!ok) {
                    continue;
                }
                double cost = (total * (1 + s.stepMarkup) + s.stepLabor) / r.count;
                if (best == null || cost < bestCost) {
                    best = r;
                    bestCost = cost;
                }
            }
            if (best == null) {
                continue;
            }
            double boostedBase = value.get(id) * s.priceMultipliers.get(id);
            if (bestCost <= boostedBase * 1.001) {
                continue;
            }
            Double f = factor.get(id);
            double rootValue = f != null && f != 0 ? bestCost / f : bestCost;
            String label = replaceFirst(best.type, "minecraft:", "") + " recipe " + best.id
                    + " (more than its base x" + jsNum(s.priceMultipliers.get(id)) + ")";
            for (String m : membersOf(id)) {
                Double fm = factor.get(m);
                value.put(m, fm != null && fm != 0 ? fm * rootValue : bestCost);
                source.put(m, m.equals(id) ? label : describeRatio(m, id) + " (" + label + ")");
                fixed.add(m);
            }
            noBoost.add(id);
            raised++;
        }
        if (raised > 0) {
            log(raised + " boosted items priced from their recipe instead of their base: "
                    + String.join(", ", new TreeSet<>(noBoost)));
        }
        return raised;
    }

    // ------------------------------------------------------------------------------------------ propagation

    private String floorKey(String id) {
        return factor.containsKey(id) ? "root:" + find(id).root : id;
    }

    private Double floorOf(String id) {
        Double f = floor.get(floorKey(id));
        if (f == null) {
            return null;
        }
        return factor.containsKey(id) ? f * factor.get(id) : f;
    }

    /**
     * Floors: something that turns, in one step, into a metal or gem with a set price is worth at least that, less the
     * step markup, or it would sell for far less than what it makes (crushed iron for a fraction of its iron). Chains
     * carry the floor back (a crushed pile, then crushed ore, then nuggets). Floors start only from set prices, so they
     * can't feed on themselves. Returns how many there are.
     */
    private int buildFloors(Set<String> anchored) {
        List<Rec> conv = new ArrayList<>();
        for (Rec r : recipes) {
            if (!r.lastResort && !r.out.startsWith("fluid:")
                    && ((!r.ings.isEmpty() && r.fluids.isEmpty()) || (r.ings.isEmpty() && r.fluids.size() == 1))) {
                conv.add(r);
            }
        }
        for (int round = 0; round < 8; round++) {
            boolean changed = false;
            for (Rec r : conv) {
                double v;
                if (anchored.contains(r.out) && value.containsKey(r.out)) {
                    v = value.get(r.out);
                } else {
                    Double f = floorOf(r.out);
                    if (f == null) {
                        continue;
                    }
                    v = f;
                }
                Set<String> targets;
                double per;
                if (!r.ings.isEmpty()) {
                    targets = new HashSet<>(r.ings.get(0));
                    for (List<String> l : r.ings) {
                        targets.retainAll(l);
                    }
                    per = v * r.count / r.ings.size() / (1 + s.stepMarkup);
                } else {
                    RecipeJson.FluidNeed f = r.fluids.get(0);
                    if (f.amount() <= 0) {
                        continue;
                    }
                    per = v * r.count / f.amount() / (1 + s.stepMarkup);
                    targets = new HashSet<>();
                    for (String id : f.ids()) {
                        targets.add("fluid:" + id);
                    }
                }
                for (String a : targets) {
                    if (anchored.contains(a) || excluded.contains(a) || a.equals(r.out)) {
                        continue;
                    }
                    boolean grp = factor.containsKey(a);
                    if (grp && factor.containsKey(r.out) && find(a).root.equals(find(r.out).root)) {
                        continue;
                    }
                    String key = grp ? "root:" + find(a).root : a;
                    double val = grp ? per / factor.get(a) : per;
                    if (val > floor.getOrDefault(key, 0.0) * 1.0001) {
                        floor.put(key, val);
                        floorVia.put(key, replaceFirst(r.type, "minecraft:", "") + " recipe " + r.id);
                        changed = true;
                    }
                }
            }
            if (!changed) {
                break;
            }
        }
        return floor.size();
    }

    /** An ingredient's value once what it leaves behind is taken off (a water bucket costs only its water). */
    private Double netValue(String id) {
        Double v = value.get(id);
        if (v == null) {
            return null;
        }
        String rem = remainder.get(id);
        Double rv = rem == null ? null : value.get(rem);
        return rv == null ? v : Math.max(0, v - rv);
    }

    /** What one of r's outputs costs with today's values, or null while an ingredient is unpriced. */
    private Double costOf(Rec r) {
        double total = r.extra;
        for (List<String> opts : r.ings) {
            double best = -1;
            for (String item : opts) {
                Double v = netValue(item);
                if (v != null && (best < 0 || v < best)) {
                    best = v;
                }
            }
            if (best < 0) {
                return null;
            }
            total += best;
        }
        for (RecipeJson.FluidNeed f : r.fluids) {
            double best = -1;
            for (String id : f.ids()) {
                Double v = value.get("fluid:" + id);
                if (v != null && (best < 0 || v < best)) {
                    best = v;
                }
            }
            if (best < 0) {
                return null;
            }
            total += best * f.amount();
        }
        double back = 0;
        for (Map.Entry<String, Double> b : r.byproducts.entrySet()) {
            Double v = value.get(b.getKey());
            if (v != null) {
                back += v * b.getValue();
            }
        }
        total = Math.max(total - back, total * 0.1);
        return r.cooking
                ? (total * (1 + s.foodMarkup) + s.foodLabor) / r.count
                : (total * (1 + s.stepMarkup) + s.stepLabor) / r.count;
    }

    /**
     * Prices items from their cheapest recipe, repeating until nothing changes. useRecipe decides which recipes this
     * pass may use, canSet which items it may price.
     */
    private void propagate(Predicate<Rec> useRecipe, Predicate<String> canSet) {
        int[] queue = new int[Math.max(16, recipes.size())];
        int tail = 0;
        boolean[] queued = new boolean[recipes.size()];
        for (int n = 0; n < recipes.size(); n++) {
            if (useRecipe.test(recipes.get(n))) {
                queue[tail++] = n;
                queued[n] = true;
            }
        }
        int head = 0;
        while (head < tail) {
            int n = queue[head++];
            queued[n] = false;
            Rec r = recipes.get(n);
            if (excluded.contains(r.out) || fixed.contains(r.out) || !canSet.test(r.out)) {
                continue;
            }
            Double costOrNull = costOf(r);
            if (costOrNull == null) {
                continue;
            }
            double cost = costOrNull;
            String fk = floorKey(r.out);
            Double fl = floorOf(r.out);
            boolean floored = fl != null && cost < fl;
            if (floored) {
                cost = fl;
            }
            Double old = value.get(r.out);
            if (old == null || cost < old * 0.999) {
                String label = floored ? "worth what it makes: " + floorVia.get(fk)
                        : replaceFirst(r.type, "minecraft:", "") + " recipe " + r.id;
                Double fOut = factor.get(r.out);
                double rootValue = fOut != null && fOut != 0 ? cost / fOut : cost;
                for (String m : membersOf(r.out)) {
                    Double fm = factor.get(m);
                    value.put(m, fm != null && fm != 0 ? fm * rootValue : cost);
                    source.put(m, m.equals(r.out) ? label : describeRatio(m, r.out) + " (" + label + ")");
                    List<Integer> users = usedBy.get(m);
                    if (users == null) {
                        continue;
                    }
                    for (int u : users) {
                        if (!queued[u] && useRecipe.test(recipes.get(u))) {
                            if (tail == queue.length) {
                                queue = Arrays.copyOf(queue, queue.length * 2);
                            }
                            queue[tail++] = u;
                            queued[u] = true;
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------ bosses

    /** Finds bosses and notes every item in their loot tables. Returns the sorted boss ids. */
    @SuppressWarnings("unchecked")
    private List<String> findBossDrops() {
        List<String> bossNames = new ArrayList<>();
        try {
            Set<String> bossIds = new LinkedHashSet<>(s.bosses);
            ResourceLocation bossTag = ResourceLocation.parse("c:bosses");
            BuiltInRegistries.ENTITY_TYPE.getTag(TagKey.create(Registries.ENTITY_TYPE, bossTag)).ifPresent(set -> {
                for (int i = 0; i < set.size(); i++) {
                    bossIds.add(BuiltInRegistries.ENTITY_TYPE.getKey(set.get(i).value()).toString());
                }
            });
            for (ResourceLocation key : BuiltInRegistries.ENTITY_TYPE.keySet()) {
                Double health = attempt("mob health", () -> {
                    EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.get(key);
                    return DefaultAttributes.hasSupplier(type)
                            ? DefaultAttributes.getSupplier((EntityType<? extends LivingEntity>) type)
                            .getBaseValue(Attributes.MAX_HEALTH)
                            : 0.0;
                });
                if (health != null && health >= s.bossMinHealth) {
                    bossIds.add(key.toString());
                }
            }
            s.notBosses.forEach(bossIds::remove);
            bossNames.addAll(bossIds);
            bossNames.sort(Comparator.naturalOrder());

            // Read each boss's loot table (and a reward chest with the same name, like Bosses of Mass Destruction
            // uses) and note every item in it
            for (String b : bossNames) {
                readTable(ns(b), "entities/" + path(b), 0);
                readTable(ns(b), "chests/" + path(b), 0);
            }
        } catch (Exception e) {
            MintMachineEconomy.LOG.error(LOG + "Could not read boss drops: {}", e.toString());
        }
        return bossNames;
    }

    private void readTable(String ns, String path, int depth) {
        attempt("boss loot table", () -> {
            ResourceLocation rl = ResourceLocation.tryBuild(ns, "loot_table/" + path + ".json");
            if (rl == null) {
                return null;
            }
            Optional<Resource> res = server.getResourceManager().getResource(rl);
            if (res.isEmpty()) {
                return null;
            }
            JsonElement json;
            try (Reader reader = res.get().openAsReader()) {
                json = JsonParser.parseReader(reader);
            }
            walkLoot(json, depth);
            return null;
        });
    }

    private void walkLoot(JsonElement el, int depth) {
        if (el == null) {
            return;
        }
        if (el.isJsonArray()) {
            for (JsonElement e : el.getAsJsonArray()) {
                walkLoot(e, depth);
            }
            return;
        }
        if (!el.isJsonObject()) {
            return;
        }
        JsonObject o = el.getAsJsonObject();
        String type = o.has("type") && o.get("type").isJsonPrimitive()
                ? replaceFirst(o.get("type").getAsString(), "minecraft:", "")
                : "";
        if (type.equals("item") && o.has("name")) {
            bossDrops.add(o.get("name").getAsString());
        }
        if (type.equals("tag") && o.has("name")) {
            bossDrops.addAll(tagItems(o.get("name").getAsString()));
        }
        if (type.equals("loot_table") && depth < 3) {
            JsonElement ref = o.has("value") ? o.get("value") : (o.has("name") ? o.get("name") : null);
            if (ref != null && ref.isJsonPrimitive()) {
                String[] parts = ref.getAsString().split(":");
                if (parts.length == 1) {
                    readTable("minecraft", parts[0], depth + 1);
                } else {
                    readTable(parts[0], parts[1], depth + 1);
                }
            }
        }
        for (Map.Entry<String, JsonElement> field : o.entrySet()) {
            JsonElement child = field.getValue();
            if (child.isJsonArray() || child.isJsonObject()) {
                walkLoot(child, depth);
            }
        }
    }

    // ------------------------------------------------------------------------------------------ rarity fallback

    /**
     * Gives guesses only to items at the head of a blocked chain, then prices what follows from recipes, and repeats.
     * A group of unpriced items that block each other (ingot and block, a crop and its seeds) is guessed together when
     * nothing outside it is in the way. So an item made from a guessed one is priced from its recipe instead of being
     * guessed too, and a guess never undercuts a real price. Returns the number of rounds.
     */
    private int fallbackWaves(int[] counts) {
        int rounds = 0;
        Set<String> unavailable = new HashSet<>();
        while (rounds < 100) {
            List<String> nodes = new ArrayList<>();
            for (String id : allIds) {
                if (!excluded.contains(id) && !value.containsKey(id)) {
                    nodes.add(id);
                }
            }
            if (nodes.isEmpty()) {
                break;
            }
            rounds++;
            List<String> fl = new ArrayList<>(fluidIds);
            fl.sort(Comparator.naturalOrder());
            for (String f : fl) {
                if (!value.containsKey("fluid:" + f) && !unavailable.contains("fluid:" + f)) {
                    nodes.add("fluid:" + f);
                }
            }
            Set<String> nodeSet = new HashSet<>(nodes);
            // a -> b: a recipe for b can't be priced because of a (every option of one of its inputs is unpriced)
            Map<String, Set<String>> edges = new HashMap<>();
            for (Rec r : recipes) {
                if (!nodeSet.contains(r.out)) {
                    continue;
                }
                for (List<String> opts : r.ings) {
                    if (opts.stream().anyMatch(value::containsKey)) {
                        continue;
                    }
                    for (String o : opts) {
                        if (nodeSet.contains(o)) {
                            edges.computeIfAbsent(o, k -> new LinkedHashSet<>()).add(r.out);
                        }
                    }
                }
                for (RecipeJson.FluidNeed f : r.fluids) {
                    if (f.ids().stream().anyMatch(id -> value.containsKey("fluid:" + id))) {
                        continue;
                    }
                    for (String id : f.ids()) {
                        if (nodeSet.contains("fluid:" + id)) {
                            edges.computeIfAbsent("fluid:" + id, k -> new LinkedHashSet<>()).add(r.out);
                        }
                    }
                }
            }
            List<List<String>> comps = PriceGraph.components(nodes, edges);
            Map<String, Integer> compOf = new HashMap<>();
            for (int k = 0; k < comps.size(); k++) {
                for (String n : comps.get(k)) {
                    compOf.put(n, k);
                }
            }
            Set<Integer> blocked = new HashSet<>();
            edges.forEach((a, bs) -> {
                for (String b : bs) {
                    if (!compOf.get(a).equals(compOf.get(b))) {
                        blocked.add(compOf.get(b));
                    }
                }
            });
            // An item nothing can make takes the price of an item it shares a material tag with (Almost Unified's
            // hidden duplicates, like Thaumaturge's brass block), or waits for that item to be priced first
            Set<String> rootItems = new HashSet<>();
            for (int k = 0; k < comps.size(); k++) {
                if (!blocked.contains(k)) {
                    for (String n : comps.get(k)) {
                        if (!n.startsWith("fluid:")) {
                            rootItems.add(n);
                        }
                    }
                }
            }
            Set<String> deferred = new HashSet<>();
            boolean aliased = false;
            for (String id : new TreeSet<>(rootItems)) {
                Set<String> sib = siblings.getOrDefault(id, Set.of());
                String best = null;
                for (String x : sib) {
                    if (value.containsKey(x) && (best == null || value.get(x) < value.get(best))) {
                        best = x;
                    }
                }
                if (best != null) {
                    double v = value.get(best);
                    if (factor.containsKey(id)) {
                        double unit = v / factor.get(id);
                        for (String m : membersOf(id)) {
                            if (!excluded.contains(m) && !value.containsKey(m)) {
                                value.put(m, unit * factor.getOrDefault(m, 1.0));
                                source.put(m, "same as " + best + " (shares its tags)");
                            }
                        }
                    } else {
                        value.put(id, v);
                        source.put(id, "same as " + best + " (shares its tags)");
                    }
                    aliased = true;
                } else if (sib.stream().anyMatch(x -> !value.containsKey(x) && !rootItems.contains(x))) {
                    deferred.add(id);
                }
            }
            if (!aliased && deferred.size() == rootItems.size()) {
                deferred.clear(); // nothing else can move: guess after all
            }
            for (int k = 0; k < comps.size(); k++) {
                if (blocked.contains(k)) {
                    continue;
                }
                List<String> items = comps.get(k).stream().filter(n -> !n.startsWith("fluid:")).toList();
                if (items.isEmpty()) {
                    unavailable.addAll(comps.get(k)); // a fluid nothing makes: recipes needing it can't set prices
                    continue;
                }
                for (String id : items) {
                    if (value.containsKey(id) || deferred.contains(id)) {
                        continue;
                    }
                    if (factor.containsKey(id)) {
                        groupGuess(id, counts);
                    } else {
                        guess(id, counts);
                    }
                }
            }
            propagate(r -> !r.lastResort, id -> !value.containsKey(id));
            propagate(r -> true, id -> !value.containsKey(id));
        }
        return rounds;
    }

    /** A rarity guess, raised to what one step turns the item into (at the normal markup) when that's worth more. */
    private void guess(String id, int[] counts) {
        giveFallback(id, counts);
        Double v0 = value.get(id);
        if (v0 == null) {
            return;
        }
        double best = v0;
        Rec via = null;
        List<String> group = membersOf(id);
        for (Rec r : onlyOf.getOrDefault(id, List.of())) {
            Double v = value.get(r.out);
            String src = source.get(r.out);
            if (v == null || group.contains(r.out)
                    || (src != null && (src.startsWith("rarity") || src.startsWith("worth what it makes")))) {
                continue;
            }
            double f = v * r.count / r.ings.size() / (1 + s.stepMarkup);
            if (f > best) {
                best = f;
                via = r;
            }
        }
        if (via != null) {
            value.put(id, best);
            source.put(id, "worth what it makes: " + replaceFirst(via.type, "minecraft:", "") + " recipe " + via.id);
            counts[2]++;
        }
    }

    /** A storage group nothing can price: its middle member (the ingot of nugget/ingot/block) takes the guess. */
    private void groupGuess(String id, int[] counts) {
        List<String> ms = new ArrayList<>(membersOf(id));
        ms.sort(Comparator.comparingDouble((String m) -> factor.getOrDefault(m, 1.0)).thenComparing(m -> m));
        String pick = ms.get((ms.size() - 1) / 2);
        guess(pick, counts);
        Double pv = value.get(pick);
        if (pv == null) {
            return;
        }
        double unit = pv / factor.getOrDefault(pick, 1.0);
        for (String m : ms) {
            if (!m.equals(pick) && !excluded.contains(m)) {
                value.put(m, unit * factor.getOrDefault(m, 1.0));
                source.put(m, describeRatio(m, pick) + " (" + source.get(pick) + ")");
            }
        }
    }

    private void giveFallback(String id, int[] counts) {
        String rarity = attempt("rarity", () -> new ItemStack(item(id)).getRarity().name());
        if (rarity == null) {
            rarity = "COMMON";
        }
        int tier = Math.max(0, RARITIES.indexOf(rarity));
        List<String> notes = new ArrayList<>();
        if (maxStackOf(id) <= 1 && !craftable.contains(id)) {
            tier += s.unstackableBonus;
            notes.add("+" + s.unstackableBonus + " unstackable");
        }
        if (bossDrops.contains(id)) {
            tier += s.bossDropBonus;
            notes.add("+" + s.bossDropBonus + " boss drop");
        }
        if (s.fallbackTiers.length == 0) {
            return;
        }
        tier = Math.max(0, Math.min(tier, s.fallbackTiers.length - 1));
        value.put(id, s.fallbackTiers[tier]);
        source.put(id, "rarity fallback (" + rarity.toLowerCase(Locale.ROOT)
                + (notes.isEmpty() ? "" : " " + String.join(" ", notes)) + ")");
        counts[0]++;
        if (!notes.isEmpty()) {
            counts[1]++;
        }
    }

    // ------------------------------------------------------------------------------------------ villagers

    /**
     * Rolls sample villagers of every job and level (and wandering traders), reads their trades, and caps every
     * item at villager_cap of the cheapest villager price. Returns how many prices were capped.
     */
    private int readVillagerPrices() {
        int capped = 0;
        try {
            ServerLevel level = server.overworld();
            int[] counts = new int[2]; // traders, offers
            for (ResourceLocation pkey : BuiltInRegistries.VILLAGER_PROFESSION.keySet()) {
                if (s.skipProfessions.contains(pkey.toString())
                        || pkey.getNamespace().equals(MintMachineEconomy.MOD_ID)) {
                    continue; // the market's villagers charge market prices, worked out from these
                }
                VillagerProfession profession = BuiltInRegistries.VILLAGER_PROFESSION.get(pkey);
                for (int lvl = 1; lvl <= 5; lvl++) {
                    final int villagerLevel = lvl;
                    for (int n = 0; n < s.villagerSamples; n++) {
                        final long seed = sampleSeed(pkey + "/" + lvl + "/" + n);
                        Villager v = attempt("villager setup", () -> {
                            Villager villager = EntityType.VILLAGER.create(level);
                            if (villager == null) {
                                return null;
                            }
                            villager.setVillagerData(villager.getVillagerData().setProfession(profession)
                                    .setLevel(villagerLevel));
                            villager.getRandom().setSeed(seed);
                            return villager;
                        });
                        if (v != null) {
                            readOffers(v, counts);
                        }
                    }
                }
            }
            for (int n = 0; n < s.villagerSamples * 3; n++) {
                final long seed = sampleSeed("wandering_trader/" + n);
                WanderingTrader w = attempt("wandering trader setup", () -> {
                    WanderingTrader trader = EntityType.WANDERING_TRADER.create(level);
                    if (trader != null) {
                        trader.getRandom().setSeed(seed);
                    }
                    return trader;
                });
                if (w != null) {
                    readOffers(w, counts);
                }
            }
            for (Map.Entry<String, Double> e : villagerUnit.entrySet()) {
                String id = e.getKey();
                double cap = e.getValue() * s.villagerCap;
                Double v = value.get(id);
                if (v != null && v > cap) {
                    value.put(id, cap);
                    source.put(id, "capped below villager price");
                    capped++;
                }
            }
            log("Villager prices: " + counts[0] + " sample traders, " + counts[1] + " offers, "
                    + villagerUnit.size() + " items villagers sell, " + capped + " capped");
        } catch (Exception e) {
            MintMachineEconomy.LOG.error(LOG + "Could not read villager prices: {}", e.toString());
        }
        return capped;
    }

    /**
     * A fixed seed for one sample trader. The sample's trades are rolled from its own random source when first read,
     * so seeding it makes the same mods give the same villager prices every time.
     */
    static long sampleSeed(String key) {
        long h = 1125899906842597L;
        for (int i = 0; i < key.length(); i++) {
            h = 31 * h + key.charAt(i);
        }
        return h;
    }

    private void readOffers(AbstractVillager trader, int[] counts) {
        MerchantOffers offers = attempt("villager trades", trader::getOffers);
        if (offers == null) {
            return;
        }
        counts[0]++;
        for (MerchantOffer offer : offers) {
            counts[1]++;
            attempt("villager offer", () -> {
                ItemCost a = offer.getItemCostA();
                Optional<ItemCost> b = offer.getItemCostB();
                double e = VillagerCoins.emeraldsIn(a.item().value(), a.count(), s);
                if (b.isPresent()) {
                    e += VillagerCoins.emeraldsIn(b.get().item().value(), b.get().count(), s);
                }
                ItemStack res = offer.getResult();
                if (e <= 0 || VillagerCoins.emeraldsIn(res.getItem(), res.getCount(), s) > 0) {
                    return null;
                }
                String rid = idOf(res.getItem());
                // Villagers charge boosted items the same multiple more
                double spurs = Math.max(1, Math.round(s.scale * Math.pow(e, s.curve))) * s.villagerBoost(rid);
                double unit = spurs / res.getCount();
                Double old = villagerUnit.get(rid);
                if (old == null || unit < old) {
                    villagerUnit.put(rid, unit);
                }
                return null;
            });
        }
    }

    // ------------------------------------------------------------------------------------------ trades

    /**
     * Anything worth a spur or more sells one at a time, paid in the largest coin that fits. Cheaper things sell in
     * batches for 1 spur. Unstackable items always sell one at a time.
     */
    private Sale buildTrade(double v, int maxStack) {
        if (v < 1) {
            if (maxStack <= 1) {
                return new Sale(1, "numismatics:spur", 1);
            }
            return new Sale((int) Math.min(s.maxBatch, Math.max(1, Math.round(1 / v))), "numismatics:spur", 1);
        }
        String bestCoin = null;
        int bestM = 0;
        double bestErr = 0;
        for (Coins.Coin c : Coins.LARGEST_FIRST) {
            long m = Math.round(v / c.value());
            if (m < 1 || m > 64) {
                continue;
            }
            double err = Math.abs(m * c.value() - v) / v;
            if (err <= s.rounding) {
                return new Sale(1, c.id(), (int) m);
            }
            if (bestCoin == null || err < bestErr) {
                bestCoin = c.id();
                bestM = (int) m;
                bestErr = err;
            }
        }
        return bestCoin != null ? new Sale(1, bestCoin, bestM) : new Sale(1, "numismatics:sun", 64);
    }

    /** Like buildTrade, but whole-spur amounts are paid exactly when one coin type can do it. */
    private Sale exactTrade(double v, int maxStack) {
        long whole = Math.round(v);
        if (v >= 1 && Math.abs(whole - v) < 1e-6) {
            for (Coins.Coin c : Coins.LARGEST_FIRST) {
                if (whole % c.value() == 0 && whole / c.value() <= 64) {
                    return new Sale(1, c.id(), (int) (whole / c.value()));
                }
            }
        }
        return buildTrade(v, maxStack);
    }

    /**
     * Storage groups pay consistently: the smallest member that sells one at a time (usually the ingot) sets the rate,
     * bigger members pay exactly that many times more, smaller ones sell in batches.
     */
    private void storageGroupRates(Map<String, Sale> trades) {
        groupMembers.forEach((root, members) -> {
            List<String> ms = new ArrayList<>();
            for (String m : members) {
                if (trades.containsKey(m)) {
                    ms.add(m);
                }
            }
            if (ms.size() < 2) {
                return;
            }
            List<String> sorted = new ArrayList<>(ms);
            sorted.sort(Comparator.comparingDouble(factor::get));
            // The anchor sets the rate for the whole group: the smallest member that sells one at a time and whose
            // single price is within rounding of its value. A nugget worth 1.78 sells for 2, which would make the ingot
            // pay 18 instead of 16, so a bigger member anchors instead and the nugget sells in batches.
            String anchor = null;
            String firstSingle = null;
            for (String m : sorted) {
                Sale t = trades.get(m);
                if (t.count != 1) {
                    continue;
                }
                if (firstSingle == null) {
                    firstSingle = m;
                }
                Double v = value.get(m);
                if (v != null && v > 0 && Math.abs(t.payout() - v) / v <= s.rounding + 1e-9) {
                    anchor = m;
                    break;
                }
            }
            if (anchor == null) {
                anchor = firstSingle;
            }
            if (anchor == null) {
                anchor = sorted.get(sorted.size() - 1);
            }
            // If a villager sells any member cheaply, the whole group's rate is capped to match
            Double rateCap = null;
            for (String m : ms) {
                Double unit = villagerUnit.get(m);
                if (unit == null) {
                    continue;
                }
                double c = unit * s.villagerCap / factor.get(m);
                if (rateCap == null || c < rateCap) {
                    rateCap = c;
                }
            }
            double fa = factor.get(anchor);
            if (rateCap != null && trades.get(anchor).payout() > rateCap * fa * 1.0001) {
                trades.put(anchor, buildTrade(rateCap * fa, maxStackOf(anchor)));
                value.put(anchor, rateCap * fa);
                source.put(anchor, "capped below villager price");
            }
            Sale ta = trades.get(anchor);
            double pa = ta.payout();
            for (String m : ms) {
                if (m.equals(anchor)) {
                    continue;
                }
                double ratio = factor.get(m) / fa;
                if (ratio > 1) {
                    trades.put(m, exactTrade(pa * ratio, maxStackOf(m)));
                    value.put(m, pa * ratio);
                } else {
                    long n = Math.round(1 / ratio);
                    if (ta.count * n > s.maxBatch) {
                        continue;
                    }
                    trades.put(m, new Sale((int) (ta.count * n), ta.coin, ta.coinCount));
                    value.put(m, pa / n);
                }
                source.put(m, describeRatio(m, anchor) + " (packs/unpacks)");
            }
        });
    }

    /**
     * Rechiseled and Chipped variants sell for the same as the block they come from (done last, so they copy the
     * block's final price). Rechiseled slabs are worth half a block and stairs a full block.
     */
    private int chiselVariants(Map<String, Sale> trades) {
        int chiselCount = 0;
        try {
            Map<String, List<String>> byPath = new HashMap<>();
            for (String id : allIds) {
                if (s.chiselMods.contains(ns(id))) {
                    continue;
                }
                byPath.computeIfAbsent(path(id), k -> new ArrayList<>()).add(id);
            }
            record Group(String path, List<String> members) {}
            List<Group> groups = new ArrayList<>();
            Set<String> halfBlocks = new HashSet<>();
            // In tag id order: a block in two groups (a leaves group and a hedge group, say) takes the price of the
            // group read last, which must be the same one every time
            List<Pair<TagKey<Item>, HolderSet.Named<Item>>> tagList =
                    new ArrayList<>(BuiltInRegistries.ITEM.getTags().toList());
            tagList.sort(Comparator.comparing(p -> p.getFirst().location().toString()));
            for (Pair<TagKey<Item>, HolderSet.Named<Item>> pair : tagList) {
                ResourceLocation tagId = pair.getFirst().location();
                String tns = tagId.getNamespace();
                String tpath = tagId.getPath();
                if (!s.chiselMods.contains(tns)) {
                    continue;
                }
                HolderSet.Named<Item> set = pair.getSecond();
                List<String> members = new ArrayList<>();
                for (int k = 0; k < set.size(); k++) {
                    members.add(idOf(set.get(k).value()));
                }
                if (tns.equals("rechiseled") && tpath.endsWith("_slabs")) {
                    halfBlocks.addAll(members);
                } else if (!(tns.equals("rechiseled") && tpath.endsWith("_stairs"))) {
                    groups.add(new Group(tpath, members));
                }
            }
            for (Group g : groups) {
                // The original block: Chipped lists it in the group; for Rechiseled it has the group's name
                List<String> outside = new ArrayList<>();
                for (String m : g.members) {
                    if (!s.chiselMods.contains(ns(m))) {
                        outside.add(m);
                    }
                }
                String origin = null;
                for (String m : outside) {
                    if (path(m).equals(g.path)) {
                        origin = m;
                        break;
                    }
                }
                if (origin == null && !outside.isEmpty()) {
                    origin = outside.get(0);
                }
                if (origin == null) {
                    List<String> named = byPath.getOrDefault(g.path, List.of());
                    for (String m : named) {
                        if (ns(m).equals("minecraft")) {
                            origin = m;
                            break;
                        }
                    }
                    if (origin == null && !named.isEmpty()) {
                        origin = named.get(0);
                    }
                }
                if (origin == null || !trades.containsKey(origin)) {
                    continue;
                }
                for (String m : g.members) {
                    if (!s.chiselMods.contains(ns(m)) || excluded.contains(m) || !exists.contains(m)) {
                        continue;
                    }
                    if (halfBlocks.contains(m)) {
                        // Half the block's pay; if that isn't a whole amount, 2 slabs pay exactly what 1 block pays
                        Sale to = trades.get(origin);
                        double v = to.payout() / 2;
                        Sale half = exactTrade(v, maxStackOf(m));
                        trades.put(m, Math.abs(half.payout() - v) < 1e-6
                                ? half
                                : new Sale(to.count * 2, to.coin, to.coinCount));
                        value.put(m, v);
                        source.put(m, "chiseled from " + origin + " (slab, half)");
                    } else {
                        trades.put(m, trades.get(origin));
                        value.put(m, value.get(origin));
                        source.put(m, "chiseled from " + origin);
                    }
                    chiselCount++;
                }
            }
        } catch (Exception e) {
            MintMachineEconomy.LOG.error(LOG + "Could not read Rechiseled/Chipped groups: {}", e.toString());
        }
        return chiselCount;
    }

    /** Explains the items in the explain setting: every recipe that makes them and what each ingredient is worth. */
    private void explain(Map<String, Sale> trades) {
        Map<String, List<Rec>> makers = new HashMap<>();
        for (Rec r : recipes) {
            makers.computeIfAbsent(r.out, k -> new ArrayList<>()).add(r);
        }
        for (String id : s.explain) {
            if (!exists.contains(id)) {
                continue;
            }
            Sale t = trades.get(id);
            log("EXPLAIN " + id + " = " + fmt(value.get(id)) + " spurs, sells "
                    + (t != null ? t.count + " for " + t.coinCount + " " + t.coin : "never")
                    + ", from: " + Objects.requireNonNullElse(source.get(id), "nothing"));
            List<Rec> list = makers.getOrDefault(id, List.of());
            for (Rec r : list.subList(0, Math.min(6, list.size()))) {
                List<String> parts = new ArrayList<>();
                for (List<String> items : r.ings) {
                    String best = null;
                    for (String i : items) {
                        Double v = value.get(i);
                        if (v != null && (best == null || v < value.get(best))) {
                            best = i;
                        }
                    }
                    parts.add(best != null ? best + "=" + fmt(value.get(best)) : items.get(0) + "=unpriced");
                }
                log("    " + r.type + " " + r.id + (r.lastResort ? " [last resort]" : "") + ": "
                        + String.join(", ", parts) + " -> makes " + r.count);
            }
        }
    }

    private static String fmt(Double v) {
        return v == null ? "unpriced" : jsNum(Math.round(v * 1000) / 1000.0);
    }
}
