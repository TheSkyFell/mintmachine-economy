package com.mintmachine.economy;

import com.mojang.serialization.MapCodec;

import net.neoforged.neoforge.common.conditions.ICondition;

/**
 * Recipe condition {"type": "mintmachine_economy:market_enabled"}: true where the market runs (single player and LAN
 * worlds by default; see market.enabled in settings.json). The Market Stall and job site recipes use it, so they
 * can't be crafted on a server where the market is off.
 */
public final class MarketCondition implements ICondition {
    public static final MarketCondition INSTANCE = new MarketCondition();
    public static final MapCodec<MarketCondition> CODEC = MapCodec.unit(INSTANCE);

    private MarketCondition() {}

    @Override
    public boolean test(IContext context) {
        return Market.enabledForData();
    }

    @Override
    public MapCodec<? extends ICondition> codec() {
        return CODEC;
    }

    @Override
    public String toString() {
        return "market_enabled";
    }
}
