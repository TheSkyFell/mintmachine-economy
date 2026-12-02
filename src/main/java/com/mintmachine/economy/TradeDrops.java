package com.mintmachine.economy;

import java.util.List;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.npc.VillagerTrades;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.village.VillagerTradesEvent;
import net.neoforged.neoforge.event.village.WandererTradesEvent;

/**
 * Items no villager offers ({@code villager_trades.dropped_results} in settings.json). Mods that add offers in code
 * (Crabber's Delight's Fisherman tackle, say) can't be stopped with data, so their offer templates are dropped here,
 * after every other mod has added its own (LOWEST priority). Each template is asked for a sample offer with no
 * villager; templates that need one (maps, enchanted books) throw and are kept as they are. Offers already saved on a
 * villager are taken off when a player right-clicks it, before the trade screen opens. Ported from the pack's
 * crabbers_tackle_trades.js and the villager part of crabbers_tackle.js.
 */
final class TradeDrops {
    private TradeDrops() {}

    static void register(IEventBus game) {
        game.addListener(EventPriority.LOWEST, TradeDrops::onVillagerTrades);
        game.addListener(EventPriority.LOWEST, TradeDrops::onWandererTrades);
        game.addListener(TradeDrops::onInteract);
    }

    private static boolean dropped(ItemStack result) {
        List<String> ids = EconomySettings.get().droppedTradeResults;
        return !ids.isEmpty() && result != null && !result.isEmpty()
                && ids.contains(BuiltInRegistries.ITEM.getKey(result.getItem()).toString());
    }

    private static boolean droppedTemplate(VillagerTrades.ItemListing listing) {
        MerchantOffer sample;
        try {
            sample = listing.getOffer(null, null);
        } catch (RuntimeException e) {
            return false;
        }
        return sample != null && dropped(sample.getResult());
    }

    private static int filter(List<VillagerTrades.ItemListing> list) {
        int before = list.size();
        list.removeIf(TradeDrops::droppedTemplate);
        return before - list.size();
    }

    private static void onVillagerTrades(VillagerTradesEvent event) {
        if (EconomySettings.get().droppedTradeResults.isEmpty()) {
            return;
        }
        int removed = 0;
        for (List<VillagerTrades.ItemListing> list : event.getTrades().values()) {
            removed += filter(list);
        }
        if (removed > 0) {
            MintMachineEconomy.LOG.info("[villager_trades] Dropped {} offer(s) from {}", removed, event.getType());
        }
    }

    private static void onWandererTrades(WandererTradesEvent event) {
        if (EconomySettings.get().droppedTradeResults.isEmpty()) {
            return;
        }
        int removed = filter(event.getGenericTrades()) + filter(event.getRareTrades());
        if (removed > 0) {
            MintMachineEconomy.LOG.info("[villager_trades] Dropped {} wandering trader offer(s)", removed);
        }
    }

    private static void onInteract(PlayerInteractEvent.EntityInteract event) {
        if (event.getLevel().isClientSide() || !(event.getTarget() instanceof AbstractVillager villager)) {
            return;
        }
        if (EconomySettings.get().droppedTradeResults.isEmpty()) {
            return;
        }
        MerchantOffers offers = villager.getOffers();
        int before = offers.size();
        if (before == 0) {
            return;
        }
        offers.removeIf(o -> dropped(o.getResult()));
        if (offers.size() < before) {
            MintMachineEconomy.LOG.info("[villager_trades] Took {} offer(s) off a {}", before - offers.size(),
                    villager.getType().getDescriptionId());
        }
    }
}
