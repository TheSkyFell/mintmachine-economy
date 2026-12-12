package com.mintmachine.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

class MarketPricesTest {
    @Test
    void cheapThingsComeInLotsForOneSpur() {
        MarketPrices.Lot wheat = MarketPrices.lot(0.056 * 2, 64);
        assertEquals(8, wheat.count());
        assertEquals(1, wheat.price());
        assertEquals(64, MarketPrices.lot(0.001, 64).count());
        assertEquals(1, MarketPrices.lot(0.001, 64).price());
        MarketPrices.Lot pearls = MarketPrices.lot(0.5, 16);
        assertEquals(2, pearls.count());
        assertEquals(1, pearls.price());
    }

    @Test
    void dearThingsSellSinglyRoundedUp() {
        MarketPrices.Lot ingot = MarketPrices.lot(4.6, 64);
        assertEquals(1, ingot.count());
        assertEquals(5, ingot.price());
        assertEquals(256, MarketPrices.lot(256, 64).price());
        MarketPrices.Lot single = MarketPrices.lot(0.3, 1);
        assertEquals(1, single.count());
        assertEquals(1, single.price());
        assertNull(MarketPrices.lot(0, 64));
        assertNull(MarketPrices.lot(Double.NaN, 64));
    }

    @Test
    void aLotNeverCostsLessPerItemThanTheUnitPrice() {
        Random r = new Random(42);
        for (int i = 0; i < 100_000; i++) {
            double unit = Math.exp(r.nextDouble() * 14 - 9); // about 0.0001 to 150
            int stack = new int[] {1, 16, 64}[r.nextInt(3)];
            MarketPrices.Lot lot = MarketPrices.lot(unit, stack);
            assertTrue(lot.price() >= 1);
            assertTrue(lot.count() >= 1 && lot.count() <= stack);
            assertTrue(lot.unit() >= unit - 1e-9, () -> unit + " sold at " + lot);
        }
    }

    @Test
    void unitPriceTakesTheHighestValueTimesMarkup() {
        assertEquals(2.0, MarketPrices.unitPrice(1.0, Double.NaN, 0, 2), 1e-12);
        assertEquals(6.0, MarketPrices.unitPrice(1.0, 3.0, 0, 2), 1e-12);
        assertEquals(10.0, MarketPrices.unitPrice(1.0, 3.0, 5.0, 2), 1e-12);
        // a markup below 1 would let a bought item sell for more, so it counts as 1
        assertEquals(1.0, MarketPrices.unitPrice(1.0, Double.NaN, 0, 0.5), 1e-12);
    }

    @Test
    void lotsPerStack() {
        assertEquals(8, MarketPrices.lotsPerStack(new MarketPrices.Lot(8, 1), 64));
        assertEquals(64, MarketPrices.lotsPerStack(new MarketPrices.Lot(1, 5), 64));
        assertEquals(1, MarketPrices.lotsPerStack(new MarketPrices.Lot(64, 1), 64));
        assertEquals(1, MarketPrices.lotsPerStack(new MarketPrices.Lot(1, 5), 1));
    }

    @Test
    void twoCoinsAreExactWhenTheyCanBeAndNeverLess() {
        for (long p = 1; p <= 70_000; p++) {
            List<MarketPrices.CoinCount> coins = MarketPrices.twoCoins(p);
            assertTrue(coins.size() >= 1 && coins.size() <= 2);
            for (MarketPrices.CoinCount c : coins) {
                assertTrue(c.count() >= 1 && c.count() <= 64, p + ": " + coins);
            }
            long sum = MarketPrices.spursIn(coins);
            assertTrue(sum >= p, p + ": " + coins);
            // rounding up costs at most one coin of the second-largest kind used
            long smallest = coins.get(coins.size() - 1).coin().value();
            assertTrue(sum - p < Math.max(smallest, 1) || coins.size() == 1, p + ": " + coins);
        }
        assertEquals(137, MarketPrices.spursIn(MarketPrices.twoCoins(137)));
        assertEquals(List.of("numismatics:cog", "numismatics:spur"),
                MarketPrices.twoCoins(137).stream().map(c -> c.coin().id()).toList());
    }

    @Test
    void describeNamesTheCoins() {
        assertEquals("2 Cogs, 1 Bevel, 1 Spur", MarketPrices.describe(137));
        assertEquals("1 Sun", MarketPrices.describe(4096));
        assertEquals("0 Spurs", MarketPrices.describe(0));
    }

    @Test
    void vendorsMatchModIdsWithWildcardsAndExclusions() {
        MarketVendor create = new MarketVendor("create", "Create", "create:brass_ingot", "engineer",
                List.of("create", "create_*", "tfmg"), List.of("create_chipped"), List.of());
        assertTrue(create.sellsMod("create"));
        assertTrue(create.sellsMod("create_sa"));
        assertTrue(create.sellsMod("tfmg"));
        assertFalse(create.sellsMod("create_chipped"));
        assertFalse(create.sellsMod("createdeco"));
        MarketVendor farming = new MarketVendor("farming", "Farming", "x", "grocer",
                List.of("farmersdelight", "*delight"), List.of("storagedelight"), List.of());
        assertTrue(farming.sellsMod("fruitsdelight"));
        assertTrue(farming.sellsMod("farmersdelight"));
        assertFalse(farming.sellsMod("storagedelight"));
        assertFalse(farming.sellsMod("delightful_x"));
    }
}
