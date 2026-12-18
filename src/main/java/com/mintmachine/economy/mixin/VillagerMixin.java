package com.mintmachine.economy.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mintmachine.economy.MarketVillagerOffers;

import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.player.Player;

/**
 * The market villagers' offers follow the trading player's discovery: set up where the game applies that player's
 * reputation prices when trading starts, and undone where it clears them when trading stops.
 */
@Mixin(Villager.class)
public abstract class VillagerMixin {
    @Inject(method = "updateSpecialPrices", at = @At("TAIL"))
    private void mintmachine_economy$hideUndiscovered(Player player, CallbackInfo ci) {
        MarketVillagerOffers.hide((Villager) (Object) this, player);
    }

    @Inject(method = "resetSpecialPrices", at = @At("TAIL"))
    private void mintmachine_economy$restore(CallbackInfo ci) {
        MarketVillagerOffers.restore((Villager) (Object) this);
    }
}
