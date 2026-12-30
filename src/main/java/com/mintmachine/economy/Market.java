package com.mintmachine.economy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.block.EntityBlock;
import net.neoforged.fml.loading.FMLEnvironment;

/**
 * The single-player market's stock: for each vendor, the items it sells and what they cost. Worked out when the
 * server starts, after the Shipping Bin prices, and only when the market is on for this world (see
 * {@link #enabledOn}).
 */
public final class Market {
    private Market() {}

    static final String LOG = "[market] ";

    /** One purchase: lot.count() of item for lot.price() spurs. */
    record Offer(Item item, MarketPrices.Lot lot) {}

    /** A vendor and what it sells, in item id order. */
    record Stock(MarketVendor vendor, List<Offer> offers, Map<Item, Offer> byItem) {}

    private static volatile List<Stock> stocks = List.of();
    private static volatile Set<Item> anyStock = Set.of();
    private static volatile boolean open;

    // ------------------------------------------------------------------------------------------ on or off

    /** Whether the market runs on this server: off on a dedicated server unless settings say "always". */
    static boolean enabledOn(MinecraftServer server) {
        return switch (EconomySettings.get().marketEnabled) {
            case "always", "on", "true" -> true;
            case "never", "off", "false" -> false;
            default -> server != null && !server.isDedicatedServer();
        };
    }

    /**
     * The same, for recipe conditions, which are read before the server object exists: a dedicated server is a
     * server-only game, single player and LAN worlds run inside the player's game.
     */
    static boolean enabledForData() {
        return switch (EconomySettings.get().marketEnabled) {
            case "always", "on", "true" -> true;
            case "never", "off", "false" -> false;
            default -> FMLEnvironment.dist.isClient();
        };
    }

    /** Whether stock was worked out for the running server (the market is on and prices were found). */
    static boolean isOpen() {
        return open;
    }

    static List<Stock> stocks() {
        return stocks;
    }

    static boolean sells(Item item) {
        return anyStock.contains(item);
    }

    static Stock stock(String vendorId) {
        for (Stock s : stocks) {
            if (s.vendor().id().equals(vendorId)) {
                return s;
            }
        }
        return null;
    }

    static void clear() {
        stocks = List.of();
        anyStock = Set.of();
        open = false;
    }

    // ------------------------------------------------------------------------------------------ building

    /** Works out the stock for this server, or clears it when the market is off. Never throws. */
    static void rebuild(MinecraftServer server) {
        clear();
        if (!enabledOn(server)) {
            MintMachineEconomy.LOG.info(LOG + "The market is off on this server (market.enabled = \"{}\").",
                    EconomySettings.get().marketEnabled);
            return;
        }
        long started = System.currentTimeMillis();
        try {
            JsonObject trades = PriceSync.latestTrades();
            if (trades == null) {
                JsonObject file = PriceCache.read();
                trades = file != null && file.has("trades") ? file.getAsJsonObject("trades") : null;
            }
            if (trades == null || trades.isEmpty()) {
                MintMachineEconomy.LOG.warn(LOG + "No Shipping Bin prices, so the market has nothing to sell.");
                return;
            }
            new Builder(server, trades).build();
            MintMachineEconomy.LOG.info(LOG + "Stock worked out in {} ms", System.currentTimeMillis() - started);
        } catch (Exception | LinkageError e) {
            MintMachineEconomy.LOG.error(LOG + "Could not work out the market's stock", e);
            clear();
        }
    }

    private static final class Builder {
        final MinecraftServer server;
        final RegistryAccess access;
        final EconomySettings s;
        final Map<Item, Double> value = new HashMap<>();
        /** Where each Shipping Bin value came from (as in shipping_prices.json). */
        final Map<Item, String> source = new HashMap<>();
        /** Items used to make something that isn't a plain block (an item, or a block with a block entity). */
        final Set<Item> usedForProducts = new HashSet<>();
        /** Items used to make anything else at all. */
        final Set<Item> usedAtAll = new HashSet<>();
        /** The cheapest recipe for each item, from what its inputs are worth (pack/unpack recipes left out). */
        final Map<Item, Double> recipeCost = new HashMap<>();
        /** The most a villager or wandering trader pays for one of each item. */
        final Map<Item, Double> villagerPays = new HashMap<>();
        final Map<String, Integer> skipped = new TreeMap<>();
        /** For explained items: the first recipe that counts them as a material, and their cheapest recipe. */
        final Map<Item, String> usedIn = new HashMap<>();
        final Map<Item, String> cheapestRecipe = new HashMap<>();
        final Set<Item> explain = new HashSet<>();

        Builder(MinecraftServer server, JsonObject trades) {
            this.server = server;
            this.access = server.registryAccess();
            this.s = EconomySettings.get();
            for (String id : s.marketExplain) {
                ResourceLocation rl = ResourceLocation.tryParse(id);
                if (rl != null && BuiltInRegistries.ITEM.containsKey(rl)) {
                    explain.add(BuiltInRegistries.ITEM.get(rl));
                }
            }
            for (Map.Entry<String, JsonElement> e : trades.entrySet()) {
                ResourceLocation id = ResourceLocation.tryParse(e.getKey());
                if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
                    continue;
                }
                try {
                    JsonArray t = e.getValue().getAsJsonArray();
                    if (t.size() > 3) {
                        Item item = BuiltInRegistries.ITEM.get(id);
                        value.put(item, t.get(3).getAsDouble());
                        source.put(item, t.size() > 4 ? t.get(4).getAsString() : "");
                    }
                } catch (RuntimeException ignored) {
                    // a malformed entry: not sold
                }
            }
        }

        void build() {
            readRecipes();
            readVillagerPayouts();

            Set<String> excludeIds = new HashSet<>(s.marketExcludeIds);
            TagKey<Item> storageBlocks = TagKey.create(Registries.ITEM, ResourceLocation.parse("c:storage_blocks"));
            // Hidden from JEI: Almost Unified's merged duplicates, and what the pack takes out of the game
            TagKey<Item> hidden = TagKey.create(Registries.ITEM,
                    ResourceLocation.parse("c:hidden_from_recipe_viewers"));
            List<Stock> built = new ArrayList<>();
            Set<Item> all = new HashSet<>();
            int raised = 0;
            List<String> raisedExamples = new ArrayList<>();
            for (MarketVendor vendor : s.marketVendors) {
                List<Set<Item>> vanilla = new ArrayList<>();
                for (String tag : vendor.vanillaTags()) {
                    vanilla.add(tagItems(tag.startsWith("#") ? tag.substring(1) : tag));
                }
                List<Offer> offers = new ArrayList<>();
                for (Map.Entry<Item, Double> e : value.entrySet()) {
                    Item item = e.getKey();
                    ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
                    String ns = key.getNamespace();
                    boolean mine = ns.equals("minecraft")
                            ? vanilla.stream().anyMatch(set -> set.contains(item))
                            : vendor.sellsMod(ns);
                    if (!mine) {
                        continue;
                    }
                    String id = key.toString();
                    boolean tell = explain.contains(item);
                    if (excludeIds.contains(id) || s.marketExcludeParts.stream().anyMatch(key.getPath()::contains)
                            || Coins.valueOf(id) > 0) {
                        skip("excluded");
                        why(tell, vendor, id, "excluded by exclude_ids or exclude_parts");
                        continue;
                    }
                    ItemStack stack = new ItemStack(item);
                    if (stack.is(hidden)) {
                        skip("hidden from JEI");
                        why(tell, vendor, id, "hidden from JEI (c:hidden_from_recipe_viewers)");
                        continue;
                    }
                    int maxStack = stack.getMaxStackSize();
                    if (maxStack <= 1) {
                        skip("doesn't stack");
                        why(tell, vendor, id, "doesn't stack");
                        continue;
                    }
                    if (item instanceof BlockItem bi) {
                        if (bi.getBlock() instanceof EntityBlock) {
                            skip("machine or container");
                            why(tell, vendor, id, "a block with a block entity");
                            continue;
                        }
                        if (!usedForProducts.contains(item) && !stack.is(storageBlocks)) {
                            skip("decorative block");
                            why(tell, vendor, id, "a plain block only used for other plain blocks");
                            continue;
                        }
                    } else if (!usedAtAll.contains(item)) {
                        skip("not used to make anything");
                        why(tell, vendor, id, "not used to make anything");
                        continue;
                    }
                    double bin = e.getValue();
                    double estimate = recipeCost.getOrDefault(item, Double.NaN);
                    double pays = villagerPays.getOrDefault(item, 0.0);
                    double unit = MarketPrices.unitPrice(bin, estimate, pays, s.marketMarkup);
                    if (unit / Math.max(1, s.marketMarkup) > s.marketMaxPrice) {
                        skip("worth more than max_price");
                        why(tell, vendor, id, "worth more than max_price");
                        continue;
                    }
                    if (!Double.isFinite(estimate) && source.getOrDefault(item, "").startsWith("rarity fallback")) {
                        // Nothing says what it's worth (made in a way the prices can't follow): selling it at a
                        // guessed price could hand out a progression item for next to nothing
                        skip("price only a rarity guess");
                        why(tell, vendor, id, "its Shipping Bin value is only a rarity guess ("
                                + ShippingValues.jsNum(bin) + ") and no recipe for it could be priced");
                        continue;
                    }
                    MarketPrices.Lot lot = MarketPrices.lot(unit, maxStack);
                    if (lot == null) {
                        skip("no price");
                        continue;
                    }
                    if (Double.isFinite(estimate) && estimate > bin * 1.5 && all.add(item)) {
                        raised++;
                        if (raisedExamples.size() < 12) {
                            raisedExamples.add(id + " " + ShippingValues.jsNum(bin) + " -> "
                                    + ShippingValues.jsNum(estimate));
                        }
                    }
                    offers.add(new Offer(item, lot));
                    why(tell, vendor, id, "sold: " + lot.count() + " for " + lot.price() + " spurs; Shipping Bin value "
                            + ShippingValues.jsNum(bin) + ", cheapest recipe "
                            + (Double.isFinite(estimate) ? ShippingValues.jsNum(estimate) + " ("
                                    + cheapestRecipe.get(item) + ")" : "none")
                            + ", villagers pay " + ShippingValues.jsNum(pays) + ", markup x"
                            + ShippingValues.jsNum(s.marketMarkup) + "; a material because of " + usedIn.get(item));
                }
                offers.sort(Comparator.comparing(o -> BuiltInRegistries.ITEM.getKey(o.item()).toString()));
                Map<Item, Offer> byItem = new LinkedHashMap<>();
                offers.forEach(o -> byItem.put(o.item(), o));
                built.add(new Stock(vendor, List.copyOf(offers), Collections.unmodifiableMap(byItem)));
                all.addAll(byItem.keySet());
            }
            stocks = List.copyOf(built);
            anyStock = Set.copyOf(all);
            open = true;
            writeStockFile(built);

            StringBuilder counts = new StringBuilder();
            for (Stock st : built) {
                if (counts.length() > 0) {
                    counts.append(", ");
                }
                counts.append(st.vendor().id()).append(' ').append(st.offers().size());
            }
            MintMachineEconomy.LOG.info(LOG + "Vendors: {}. Left out: {}", counts, skipped);
            MintMachineEconomy.LOG.info(LOG + "{} items cost more here than their Shipping Bin value suggests, "
                    + "because a recipe for them costs more{}", raised,
                    raisedExamples.isEmpty() ? "" : ", for example " + String.join(", ", raisedExamples));
            if (!villagerPays.isEmpty()) {
                MintMachineEconomy.LOG.info(LOG + "Villagers buy {} items; the market never sells those for less "
                        + "than villagers pay", villagerPays.size());
            }
        }

        /**
         * What's left in the grid after crafting with item (the bucket of a water bucket): it isn't used up, so it
         * doesn't count towards the recipe's cost.
         */
        double remainderValue(Item item) {
            try {
                ItemStack rest = new ItemStack(item).getCraftingRemainingItem();
                if (rest.isEmpty() || rest.getItem() == item) {
                    return 0;
                }
                return value.getOrDefault(rest.getItem(), 0.0) * rest.getCount();
            } catch (RuntimeException | LinkageError e) {
                return 0;
            }
        }

        static boolean isPartMade(Item item) {
            String path = BuiltInRegistries.ITEM.getKey(item).getPath();
            return path.startsWith("incomplete_") || path.startsWith("unfinished_");
        }

        /** config/mintmachine_economy/market_stock.txt: every vendor's stock and prices, to look over. */
        void writeStockFile(List<Stock> built) {
            StringBuilder sb = new StringBuilder();
            sb.append("# What the market sells, worked out ").append(LocalDateTime.now().withNano(0))
                    .append(". Written each time a world with the market on starts; changing this file does "
                            + "nothing (use the market section of settings.json).\n");
            for (Stock st : built) {
                sb.append("\n[").append(st.vendor().id()).append("] ").append(st.offers().size()).append(" items\n");
                for (Offer o : st.offers()) {
                    sb.append(BuiltInRegistries.ITEM.getKey(o.item())).append('\t').append(o.lot().count())
                            .append(" for ").append(o.lot().price()).append("\n");
                }
            }
            try {
                Path path = EconomySettings.folder().resolve("market_stock.txt");
                Files.createDirectories(path.getParent());
                Files.writeString(path, sb.toString());
            } catch (IOException e) {
                MintMachineEconomy.LOG.warn(LOG + "Could not write market_stock.txt: {}", e.toString());
            }
        }

        void skip(String why) {
            skipped.merge(why, 1, Integer::sum);
        }

        void why(boolean tell, MarketVendor vendor, String id, String text) {
            if (tell) {
                MintMachineEconomy.LOG.info(LOG + "explain {} ({}): {}", id, vendor.id(), text);
            }
        }

        Set<Item> tagItems(String tag) {
            Set<Item> out = new HashSet<>();
            ResourceLocation rl = ResourceLocation.tryParse(tag);
            if (rl == null) {
                return out;
            }
            BuiltInRegistries.ITEM.getTag(TagKey.create(Registries.ITEM, rl))
                    .ifPresent(set -> set.forEach(h -> out.add(h.value())));
            return out;
        }

        // -------------------------------------------------------------------------------------- recipes

        private record Rec(String id, Item out, int count, List<List<Item>> ings, Set<Item> inputs) {}

        /** Recipe types that break things down (decorative blocks are recycled with these). */
        private static final Set<String> BREAKDOWN_TYPES = Set.of("create:crushing", "create:milling");

        /** Mods whose recipes are sales, not crafting. */
        private static final Set<String> SELLING_TYPES = Set.of("shippingbin", "selling_bin", "sellingbin");

        void readRecipes() {
            List<Rec> recs = new ArrayList<>();
            /** For each item, the items a recipe with only that input makes (to spot pack/unpack pairs). */
            Map<Item, Set<Item>> singleInputMakes = new HashMap<>();
            for (RecipeHolder<?> holder : server.getRecipeManager().getRecipes()) {
                try {
                    Recipe<?> r = holder.value();
                    ResourceLocation type = BuiltInRegistries.RECIPE_TYPE.getKey(r.getType());
                    if (type != null && SELLING_TYPES.contains(type.getNamespace())) {
                        continue; // Shipping/Selling Bin trades: every priced item "makes" coins there
                    }
                    ItemStack result = r.getResultItem(access);
                    Item out = result == null || result.isEmpty() ? null : result.getItem();
                    if (out != null && Coins.valueOf(BuiltInRegistries.ITEM.getKey(out).toString()) > 0) {
                        continue; // coin exchange, or anything else that turns items into coins
                    }
                    boolean product = out == null || !(out instanceof BlockItem bi)
                            || bi.getBlock() instanceof EntityBlock;
                    List<List<Item>> ings = new ArrayList<>();
                    Set<Item> inputs = new HashSet<>();
                    for (Ingredient ing : r.getIngredients()) {
                        if (ing == null || ing.isEmpty()) {
                            continue;
                        }
                        List<Item> options = new ArrayList<>();
                        for (ItemStack st : ing.getItems()) {
                            if (!st.isEmpty()) {
                                options.add(st.getItem());
                            }
                        }
                        if (options.isEmpty()) {
                            continue;
                        }
                        ings.add(options);
                        inputs.addAll(options);
                    }
                    boolean breaksDown = type != null && BREAKDOWN_TYPES.contains(type.toString());
                    for (Item in : inputs) {
                        if (in == out) {
                            continue;
                        }
                        usedAtAll.add(in);
                        // Crushing or milling a block back into its materials doesn't make the block a material
                        if (product && !(breaksDown && in instanceof BlockItem)) {
                            usedForProducts.add(in);
                        }
                        if (explain.contains(in)) {
                            if (product && !(breaksDown && in instanceof BlockItem)) {
                                String was = usedIn.get(in);
                                if (was == null || was.endsWith("(makes a plain block)")) {
                                    usedIn.put(in, holder.id().toString());
                                }
                            } else {
                                usedIn.putIfAbsent(in, holder.id() + " (makes a plain block)");
                            }
                        }
                    }
                    if (out != null && !ings.isEmpty()) {
                        recs.add(new Rec(holder.id().toString(), out, Math.max(1, result.getCount()), ings, inputs));
                        if (inputs.size() == 1) {
                            singleInputMakes.computeIfAbsent(inputs.iterator().next(), k -> new HashSet<>()).add(out);
                        }
                    }
                } catch (Exception | LinkageError e) {
                    skip("unreadable recipe");
                }
            }
            for (Rec rec : recs) {
                if (rec.inputs().contains(rec.out())) {
                    continue;
                }
                if (rec.inputs().size() == 1) {
                    Item only = rec.inputs().iterator().next();
                    Set<Item> back = singleInputMakes.get(rec.out());
                    if (back != null && back.contains(only)) {
                        continue; // packing into a block or unpacking it: says nothing new about the price
                    }
                }
                double cost = 0;
                boolean priced = true;
                for (List<Item> options : rec.ings()) {
                    double cheapest = Double.POSITIVE_INFINITY;
                    for (Item o : options) {
                        Double v = value.get(o);
                        if (v != null) {
                            v = Math.max(0, v - remainderValue(o));
                            if (v < cheapest) {
                                cheapest = v;
                            }
                        }
                    }
                    if (!Double.isFinite(cheapest)) {
                        if (options.stream().allMatch(Builder::isPartMade)) {
                            continue; // Create's half-made item between assembly steps: its inputs are counted
                        }
                        priced = false;
                        break;
                    }
                    cost += cheapest;
                }
                if (!priced) {
                    continue;
                }
                double each = cost / rec.count();
                Double was = recipeCost.get(rec.out());
                if (was == null || each < was) {
                    recipeCost.put(rec.out(), each);
                    cheapestRecipe.put(rec.out(), rec.id());
                }
            }
        }

        // -------------------------------------------------------------------------------------- villagers

        /**
         * What villagers and wandering traders pay for items, so the market never sells something for less than a
         * villager would pay for it. Uses the same seeded sample traders as the Shipping Bin prices.
         */
        void readVillagerPayouts() {
            try {
                ServerLevel level = server.overworld();
                for (ResourceLocation pkey : BuiltInRegistries.VILLAGER_PROFESSION.keySet()) {
                    if (pkey.getNamespace().equals(MintMachineEconomy.MOD_ID)
                            || s.skipProfessions.contains(pkey.toString())) {
                        continue;
                    }
                    VillagerProfession profession = BuiltInRegistries.VILLAGER_PROFESSION.get(pkey);
                    for (int lvl = 1; lvl <= 5; lvl++) {
                        for (int n = 0; n < s.villagerSamples; n++) {
                            Villager v = EntityType.VILLAGER.create(level);
                            if (v == null) {
                                continue;
                            }
                            v.setVillagerData(v.getVillagerData().setProfession(profession).setLevel(lvl));
                            v.getRandom().setSeed(ShippingValues.sampleSeed(pkey + "/" + lvl + "/" + n));
                            readPayouts(v);
                        }
                    }
                }
                for (int n = 0; n < s.villagerSamples * 3; n++) {
                    WanderingTrader w = EntityType.WANDERING_TRADER.create(level);
                    if (w != null) {
                        w.getRandom().setSeed(ShippingValues.sampleSeed("wandering_trader/" + n));
                        readPayouts(w);
                    }
                }
            } catch (Exception | LinkageError e) {
                MintMachineEconomy.LOG.warn(LOG + "Could not read what villagers pay: {}", e.toString());
            }
        }

        private void readPayouts(AbstractVillager trader) {
            MerchantOffers offers;
            try {
                offers = trader.getOffers();
            } catch (Exception | LinkageError e) {
                return;
            }
            for (MerchantOffer offer : offers) {
                try {
                    ItemStack res = offer.getResult();
                    double e = VillagerCoins.emeraldsIn(res.getItem(), res.getCount(), s);
                    if (e <= 0) {
                        continue; // the trader sells: not a payout
                    }
                    ItemCost a = offer.getItemCostA();
                    if (VillagerCoins.emeraldsIn(a.item().value(), a.count(), s) > 0 || a.count() <= 0) {
                        continue;
                    }
                    Optional<ItemCost> b = offer.getItemCostB();
                    if (b.isPresent() && b.get().count() > 0) {
                        continue; // two items for coins: can't tell what each is worth
                    }
                    double spurs = VillagerCoins.priceInSpurs(e, s);
                    double unit = spurs / a.count();
                    villagerPays.merge(a.item().value(), unit, Math::max);
                } catch (Exception | LinkageError ignored) {
                    // an odd offer: skip it
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------ helpers

    static String nameKey(MarketVendor vendor) {
        return "vendor." + MintMachineEconomy.MOD_ID + "." + vendor.id().toLowerCase(Locale.ROOT);
    }

    /** The vendors a villager profession sells for (its path: engineer, technician, grocer, arcanist). */
    static List<Stock> forVillager(String profession) {
        List<Stock> out = new ArrayList<>();
        for (Stock st : stocks) {
            if (st.vendor().villager().equals(profession) && !st.offers().isEmpty()) {
                out.add(st);
            }
        }
        return out;
    }

    static Holder<Item> holder(Item item) {
        return BuiltInRegistries.ITEM.wrapAsHolder(item);
    }
}
