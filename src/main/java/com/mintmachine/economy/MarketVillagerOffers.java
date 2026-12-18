package com.mintmachine.economy;

import java.util.Map;
import java.util.WeakHashMap;

import com.mintmachine.economy.mixin.MerchantOfferAccessor;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.trading.MerchantOffer;

/**
 * The market villagers keep to the market's discovery rule: while a player trades with an Engineer, Technician, Grocer
 * or Arcanist, each offer of an item that player hasn't discovered shows as out of stock, and it comes back when the
 * trading stops. The villager's offers stay the same for everyone; only one player trades with a villager at a time,
 * the way the game's own reputation discounts work. Called from {@code VillagerMixin}.
 */
public final class MarketVillagerOffers {
    private MarketVillagerOffers() {}

    /** Offers marked out of stock for the current trading player, with the uses they had before (server thread). */
    private static final Map<MerchantOffer, Integer> HIDDEN = new WeakHashMap<>();

    /** Trading starts: mark the offers this player can't see yet. */
    public static void hide(Villager villager, Player player) {
        if (villager.level().isClientSide() || !(player instanceof ServerPlayer sp)
                || MarketContent.jobOf(villager.getVillagerData().getProfession()) == null
                || !EconomySettings.get().marketDiscovery || !Market.isOpen()) {
            return;
        }
        for (MerchantOffer offer : villager.getOffers()) {
            Item item = offer.getResult().getItem();
            if (offer.isOutOfStock() || HIDDEN.containsKey(offer) || !Market.sells(item)
                    || MarketDiscovery.has(sp, item)) {
                continue;
            }
            HIDDEN.put(offer, offer.getUses());
            offer.setToOutOfStock();
        }
    }

    /** Trading stops: give the hidden offers back the uses they had. */
    public static void restore(Villager villager) {
        if (villager.level().isClientSide() || HIDDEN.isEmpty()) {
            return;
        }
        for (MerchantOffer offer : villager.getOffers()) {
            Integer uses = HIDDEN.remove(offer);
            if (uses != null) {
                ((MerchantOfferAccessor) (Object) offer).mintmachine_economy$setUses(uses);
            }
        }
    }
}
