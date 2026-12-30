package com.mintmachine.economy;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.ItemCost;
import net.minecraft.world.item.trading.MerchantOffer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.village.VillagerTradesEvent;

/**
 * The Engineer, Technician, Grocer and Arcanist sell their vendors' market stock for coins: cheap materials as
 * Novices, dearer ones as they level up (the stock in price order, split into five). Their prices are the market's
 * (rounded up to fit two coin slots), reputation doesn't lower them, and their trades are already in coins, so
 * {@link VillagerCoins} leaves them alone. Like the stall, they keep to discovery: offers of items the trading player
 * hasn't had show as out of stock ({@link MarketVillagerOffers}). Where the market is off, or market.villagers is
 * false, they offer nothing new.
 */
final class MarketVillagers {
    private MarketVillagers() {}

    private static final int[] XP = {2, 10, 20, 30, 30};
    private static final int LISTINGS_PER_LEVEL = 6;

    static void register(IEventBus game) {
        game.addListener(MarketVillagers::onTrades);
    }

    private static void onTrades(VillagerTradesEvent event) {
        MarketContent.Job job = MarketContent.jobOf(event.getType());
        if (job == null) {
            return;
        }
        for (int level = 1; level <= 5; level++) {
            List<VillagerTrades.ItemListing> list = event.getTrades().get(level);
            if (list == null) {
                continue;
            }
            for (int i = 0; i < LISTINGS_PER_LEVEL; i++) {
                list.add(new Listing(job.profession(), level));
            }
        }
    }

    /** One offer slot: a random item from this level's fifth of the profession's stock. */
    record Listing(String profession, int level) implements VillagerTrades.ItemListing {
        @Override
        public MerchantOffer getOffer(Entity trader, RandomSource random) {
            MinecraftServer server = trader.level().getServer();
            if (!EconomySettings.get().marketVillagers || !Market.isOpen() || !Market.enabledOn(server)) {
                return null;
            }
            Map<Item, Market.Offer> unique = new LinkedHashMap<>();
            for (Market.Stock stock : Market.forVillager(profession)) {
                for (Market.Offer o : stock.offers()) {
                    unique.putIfAbsent(o.item(), o);
                }
            }
            List<Market.Offer> pool = new ArrayList<>(unique.values());
            if (pool.isEmpty()) {
                return null;
            }
            pool.sort(Comparator.comparingDouble((Market.Offer o) -> o.lot().unit())
                    .thenComparing(o -> BuiltInRegistries.ITEM.getKey(o.item())
                            .toString()));
            int from = (level - 1) * pool.size() / 5;
            int to = Math.max(from + 1, level * pool.size() / 5);
            Market.Offer pick = pool.get(Math.min(pool.size() - 1, from + random.nextInt(to - from)));
            List<MarketPrices.CoinCount> coins = MarketPrices.twoCoins(pick.lot().price());
            ItemCost a = new ItemCost(coins.get(0).coin().item(), coins.get(0).count());
            Optional<ItemCost> b = coins.size() > 1
                    ? Optional.of(new ItemCost(coins.get(1).coin().item(), coins.get(1).count()))
                    : Optional.empty();
            ItemStack result = new ItemStack(pick.item(), pick.lot().count());
            // priceMultiplier 0: reputation and demand don't change the price
            return new MerchantOffer(a, b, result, 12, XP[level - 1], 0f);
        }
    }
}
