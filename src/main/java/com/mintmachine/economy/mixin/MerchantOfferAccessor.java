package com.mintmachine.economy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.item.trading.MerchantOffer;

/** Puts back the uses an offer had before {@code MarketVillagerOffers} marked it out of stock. */
@Mixin(MerchantOffer.class)
public interface MerchantOfferAccessor {
    @Accessor("uses")
    void mintmachine_economy$setUses(int uses);
}
