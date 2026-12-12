package com.mintmachine.economy;

import java.util.ArrayList;
import java.util.List;

/** The market's price arithmetic, kept apart from the game so it can be tested on its own. */
final class MarketPrices {
    private MarketPrices() {}

    /** How many items one purchase gives, and what it costs in spurs. */
    record Lot(int count, long price) {
        /** Spurs per item. */
        double unit() {
            return (double) price / count;
        }
    }

    /**
     * What the market charges per item: the higher of the Shipping Bin value and the recipe estimate, and of what a
     * villager pays for one, times markup (at least 1).
     */
    static double unitPrice(double binValue, double recipeEstimate, double villagerPays, double markup) {
        double v = Math.max(binValue, Double.isFinite(recipeEstimate) ? recipeEstimate : 0);
        v = Math.max(v, villagerPays);
        return v * Math.max(1, markup);
    }

    /**
     * One purchase at no less than unit spurs per item. Anything worth a spur or more is sold one at a time for its
     * price rounded up to whole spurs. Cheaper things come in a lot of as many as 1 spur buys (at most a stack).
     */
    static Lot lot(double unit, int maxStack) {
        if (!(unit > 0)) {
            return null;
        }
        int stack = Math.max(1, maxStack);
        if (unit >= 1 || stack == 1) {
            return new Lot(1, (long) Math.ceil(unit - 1e-9));
        }
        int count = (int) Math.min(stack, Math.floor(1 / unit + 1e-9));
        count = Math.max(1, count);
        return new Lot(count, Math.max(1, (long) Math.ceil(count * unit - 1e-9)));
    }

    /** How many lots fit in one stack (at least one). */
    static int lotsPerStack(Lot lot, int maxStack) {
        return Math.max(1, maxStack / Math.max(1, lot.count()));
    }

    /** One coin type and how many of it. */
    record CoinCount(Coins.Coin coin, int count) {}

    /**
     * A price in at most two stacks of coins (as a villager trade needs), worth at least spurs: exact when two coin
     * types can make it, rounded up to the next coin otherwise.
     */
    static List<CoinCount> twoCoins(long spurs) {
        long p = Math.max(1, spurs);
        List<Coins.Coin> ladder = Coins.LARGEST_FIRST;
        for (Coins.Coin big : ladder) {
            if (big.value() > p) {
                continue;
            }
            long a = p / big.value();
            if (a > 64) {
                return List.of(new CoinCount(big, 64)); // beyond 64 of the largest coin: the most a slot holds
            }
            long rest = p - a * big.value();
            if (rest == 0) {
                return List.of(new CoinCount(big, (int) a));
            }
            for (Coins.Coin small : ladder) {
                if (small.value() >= big.value()) {
                    continue;
                }
                if (rest % small.value() == 0 && rest / small.value() <= 64) {
                    return List.of(new CoinCount(big, (int) a), new CoinCount(small, (int) (rest / small.value())));
                }
            }
            // Not exact in two coins: round the remainder up with the next coin down, or add one more big coin
            int idx = ladder.indexOf(big);
            if (idx + 1 < ladder.size()) {
                Coins.Coin small = ladder.get(idx + 1);
                long b = (rest + small.value() - 1) / small.value();
                if (b <= 64) {
                    List<CoinCount> out = new ArrayList<>();
                    out.add(new CoinCount(big, (int) a));
                    out.add(new CoinCount(small, (int) b));
                    return out;
                }
            }
            return a + 1 <= 64 ? List.of(new CoinCount(big, (int) a + 1)) : List.of(new CoinCount(big, 64));
        }
        return List.of(new CoinCount(ladder.get(ladder.size() - 1), (int) p));
    }

    /** Total spurs in coin counts. */
    static long spursIn(List<CoinCount> coins) {
        long sum = 0;
        for (CoinCount c : coins) {
            sum += (long) c.coin().value() * c.count();
        }
        return sum;
    }

    /** A price for people: "1 Cog, 3 Bevels" or "5 Spurs". */
    static String describe(long spurs) {
        StringBuilder sb = new StringBuilder();
        long left = spurs;
        for (Coins.Coin c : Coins.LARGEST_FIRST) {
            long n = left / c.value();
            if (n > 0) {
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(n).append(' ').append(n == 1 ? c.singular() : c.plural());
                left -= n * c.value();
            }
        }
        return sb.length() == 0 ? "0 Spurs" : sb.toString();
    }
}
