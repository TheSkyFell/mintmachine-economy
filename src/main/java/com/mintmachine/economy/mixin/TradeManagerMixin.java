package com.mintmachine.economy.mixin;

import java.util.Set;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.mintmachine.economy.IndexedInputs;
import com.mintmachine.economy.ShippingInputs;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import tfar.shippingbin.trades.TradeManager;

/**
 * Shipping Bin 1 (1.21.1): {@code isInput} tests every trade's ingredient for each stack it is asked about. Answered
 * from {@link ShippingInputs} instead. If the bin's class ever changes shape this mixin is left out (the config isn't
 * required), and the bin checks items its own way.
 */
@Mixin(value = TradeManager.class, remap = false)
public abstract class TradeManagerMixin implements IndexedInputs {
    @Shadow(remap = false)
    Set<Ingredient> allowedInputs;

    @Unique
    private volatile ShippingInputs mintmachine_economy$inputs;

    @Inject(method = "isInput", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
    private void mintmachine_economy$fromSet(ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (stack == null) {
            return;
        }
        ShippingInputs cached = mintmachine_economy$inputs;
        ShippingInputs inputs = ShippingInputs.upToDate(cached, allowedInputs);
        if (inputs == null) {
            return;
        }
        if (inputs != cached) {
            mintmachine_economy$inputs = inputs;
        }
        cir.setReturnValue(inputs.accepts(stack));
    }

    @Override
    public void mintmachine_economy$forgetInputs() {
        mintmachine_economy$inputs = null;
    }
}
