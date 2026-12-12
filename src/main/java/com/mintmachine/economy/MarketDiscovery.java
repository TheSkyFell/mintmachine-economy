package com.mintmachine.economy;

import java.util.HashSet;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.ServerStatsCounter;
import net.minecraft.stats.Stats;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

/**
 * Which market items a player has discovered: an item counts once the player has picked one up or crafted one (the
 * game's own statistics, so this covers everything before the market was added) or held one in their inventory (looked
 * at every two seconds, which catches items taken out of chests and machines). Creative players have discovered
 * everything.
 */
final class MarketDiscovery {
    private MarketDiscovery() {}

    private static final int EVERY = 40;

    static void register(IEventBus game) {
        game.addListener(MarketDiscovery::onPlayerTick);
    }

    private static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.tickCount % EVERY != 0
                || !Market.isOpen() || !EconomySettings.get().marketDiscovery) {
            return;
        }
        HashSet<String> seen = player.getData(MarketContent.DISCOVERED);
        boolean changed = false;
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && Market.sells(stack.getItem())
                    && seen.add(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString())) {
                changed = true;
            }
        }
        if (changed) {
            player.setData(MarketContent.DISCOVERED, seen);
        }
    }

    /** Whether the player may buy this item at the market. */
    static boolean has(ServerPlayer player, Item item) {
        if (!EconomySettings.get().marketDiscovery || player.isCreative()) {
            return true;
        }
        if (player.getData(MarketContent.DISCOVERED).contains(BuiltInRegistries.ITEM.getKey(item).toString())) {
            return true;
        }
        ServerStatsCounter stats = player.getStats();
        return stats.getValue(Stats.ITEM_PICKED_UP.get(item)) > 0 || stats.getValue(Stats.ITEM_CRAFTED.get(item)) > 0;
    }
}
