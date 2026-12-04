package com.mintmachine.economy;

import java.util.ConcurrentModificationException;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiPredicate;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

/**
 * A quick answer to the Shipping Bin's "can this item be sold?".
 * <p>
 * The bin keeps one ingredient per trade and tests them all, one after another, each time it is asked. This mod gives
 * it a trade for every priced item (about 40,000 in the Create: Mint &amp; Machine pack), and the bin asks once for
 * every slot a shift-click tries, so one shift-click into a part-filled bin cost up to a million tests on the server
 * thread. This keeps the items those ingredients accept in a set, read again whenever the bin's list changes.
 * <p>
 * The answer is the same as the bin's own: an ordinary ingredient accepts a stack exactly when one of its items is the
 * stack's item. Ingredients that decide some other way (custom ones, and the empty ingredient) are still asked.
 */
public final class ShippingInputs {
    private static final BiPredicate<Ingredient, ItemStack> ASK = Ingredient::test;
    private static final AtomicBoolean LOGGED = new AtomicBoolean();
    private static volatile boolean off;

    private final Set<Ingredient> source;
    private final int size;
    private final InputIndex<Item, Ingredient> index;

    private ShippingInputs(Set<Ingredient> allowed) {
        this.source = allowed;
        this.size = allowed.size();
        this.index = new InputIndex<>(allowed, ShippingInputs::itemsOf);
    }

    /**
     * The set for the bin's list as it is now: {@code cached} if the list hasn't changed since it was built, a new
     * one otherwise. Null when there is none to give, and the bin should work the answer out itself.
     */
    public static ShippingInputs upToDate(ShippingInputs cached, Set<Ingredient> allowed) {
        if (off || allowed == null) {
            return null;
        }
        if (cached != null && cached.source == allowed && cached.size == allowed.size()) {
            return cached;
        }
        try {
            ShippingInputs built = new ShippingInputs(allowed);
            if (LOGGED.compareAndSet(false, true)) {
                MintMachineEconomy.LOG.info(ShippingValues.LOG
                        + "The Shipping Bin checks items against a set of {} sellable items ({} trade ingredients, "
                        + "{} still asked one by one)", built.index.indexed(), built.size, built.index.asked());
            }
            return built;
        } catch (ConcurrentModificationException e) {
            return null; // the list is being filled on another thread; the next check reads it again
        } catch (RuntimeException | LinkageError e) {
            off = true;
            MintMachineEconomy.LOG.warn(ShippingValues.LOG
                    + "Could not read the Shipping Bin's accepted items into a set; it checks them one by one as "
                    + "before: {}", e.toString());
            return null;
        }
    }

    public boolean accepts(ItemStack stack) {
        return index.accepts(stack.getItem(), stack, ASK);
    }

    /** The items an ordinary ingredient accepts; null for one that has to be asked. As Ingredient.test decides. */
    private static Item[] itemsOf(Ingredient ingredient) {
        if (ingredient.isCustom() || ingredient.isEmpty()) {
            return null;
        }
        ItemStack[] stacks = ingredient.getItems();
        Item[] items = new Item[stacks.length];
        for (int i = 0; i < stacks.length; i++) {
            items[i] = stacks[i].getItem();
        }
        return items;
    }
}
