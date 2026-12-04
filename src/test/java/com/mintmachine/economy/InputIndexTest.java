package com.mintmachine.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.BiPredicate;

import org.junit.jupiter.api.Test;

class InputIndexTest {
    /** Stands in for an item: two are the same only if they are the same object. */
    private static final class Thing {
        final String name;

        Thing(String name) {
            this.name = name;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Thing t && t.name.equals(name);
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }
    }

    /** Stands in for an ingredient: ordinary ones accept their things, the others decide by name length. */
    private record Wants(Thing[] things, int nameLength) {
        boolean ordinary() {
            return nameLength < 0;
        }

        boolean test(Thing t) {
            if (!ordinary()) {
                return t.name.length() == nameLength;
            }
            for (Thing mine : things) {
                if (mine == t) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final BiPredicate<Wants, Thing> ASK = Wants::test;

    private static InputIndex<Thing, Wants> index(List<Wants> all) {
        return new InputIndex<>(all, w -> w.ordinary() ? w.things() : null);
    }

    @Test
    void acceptsWhatAnOrdinaryIngredientHolds() {
        Thing iron = new Thing("iron");
        Thing gold = new Thing("gold");
        InputIndex<Thing, Wants> index = index(List.of(new Wants(new Thing[] {iron}, -1)));
        assertTrue(index.accepts(iron, iron, ASK));
        assertFalse(index.accepts(gold, gold, ASK));
        assertEquals(1, index.indexed());
        assertEquals(0, index.asked());
    }

    @Test
    void tellsItemsApartByIdentityNotEquality() {
        Thing iron = new Thing("iron");
        Thing lookalike = new Thing("iron");
        InputIndex<Thing, Wants> index = index(List.of(new Wants(new Thing[] {iron}, -1)));
        assertTrue(index.accepts(iron, iron, ASK));
        assertFalse(index.accepts(lookalike, lookalike, ASK));
    }

    @Test
    void stillAsksTheIngredientsThatCannotBeListed() {
        Thing iron = new Thing("iron");
        Thing copper = new Thing("copper");
        InputIndex<Thing, Wants> index = index(List.of(new Wants(new Thing[0], 6)));
        assertTrue(index.accepts(copper, copper, ASK));
        assertFalse(index.accepts(iron, iron, ASK));
        assertEquals(0, index.indexed());
        assertEquals(1, index.asked());
    }

    @Test
    void anEmptyListAcceptsNothing() {
        Thing iron = new Thing("iron");
        assertFalse(index(List.of()).accepts(iron, iron, ASK));
    }

    @Test
    void agreesWithAskingEveryIngredient() {
        Random random = new Random(20261204);
        for (int round = 0; round < 300; round++) {
            List<Thing> things = new ArrayList<>();
            for (int i = 0, n = 1 + random.nextInt(60); i < n; i++) {
                // Short names repeat, so equal-but-different things turn up
                things.add(new Thing("t".repeat(1 + random.nextInt(8))));
            }
            List<Wants> all = new ArrayList<>();
            for (int i = 0, n = random.nextInt(40); i < n; i++) {
                if (random.nextInt(6) == 0) {
                    all.add(new Wants(new Thing[0], 1 + random.nextInt(8)));
                    continue;
                }
                Thing[] mine = new Thing[random.nextInt(4)];
                for (int k = 0; k < mine.length; k++) {
                    mine[k] = things.get(random.nextInt(things.size()));
                }
                all.add(new Wants(mine, -1));
            }
            InputIndex<Thing, Wants> index = index(all);
            for (Thing t : things) {
                boolean slow = all.stream().anyMatch(w -> w.test(t));
                assertEquals(slow, index.accepts(t, t, ASK), "round " + round + ", " + t.name);
            }
        }
    }
}
