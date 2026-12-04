package com.mintmachine.economy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;

/**
 * Answers "does any of these ingredients accept this item?" from a set built once, instead of asking every ingredient
 * in turn. Ingredients that can say which items they accept go into the set; the rest are still asked one by one.
 *
 * @param <K> what an item is told apart by (compared by identity)
 * @param <G> an ingredient
 */
final class InputIndex<K, G> {
    private final Set<K> keys = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<G> asked = new ArrayList<>();

    /**
     * @param keysOf the items an ingredient accepts, or null for one that has to be asked each time
     */
    InputIndex(Iterable<G> ingredients, Function<G, K[]> keysOf) {
        for (G ingredient : ingredients) {
            K[] accepted = keysOf.apply(ingredient);
            if (accepted == null) {
                asked.add(ingredient);
                continue;
            }
            Collections.addAll(keys, accepted);
        }
    }

    /**
     * @param key the item's key
     * @param item what the ingredients that are asked each time are asked about
     */
    <T> boolean accepts(K key, T item, BiPredicate<G, T> ask) {
        if (keys.contains(key)) {
            return true;
        }
        for (G ingredient : asked) {
            if (ask.test(ingredient, item)) {
                return true;
            }
        }
        return false;
    }

    /** How many different items the set holds. */
    int indexed() {
        return keys.size();
    }

    /** How many ingredients are still asked one by one. */
    int asked() {
        return asked.size();
    }
}
