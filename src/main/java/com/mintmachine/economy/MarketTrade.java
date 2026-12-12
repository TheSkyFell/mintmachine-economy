package com.mintmachine.economy;

import dev.ithundxr.createnumismatics.content.backend.BankAccount;

import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Buying at the market. The server checks everything again (the market is on, the screen is open and in reach, the item
 * is stocked and discovered), takes the price from the coins in the inventory (giving change) and then from a bound
 * Bank Card in the offhand, and gives the items. Money is never created: the coins left are worth exactly what the
 * player had minus the price, and the bank pays only what the coins didn't cover.
 */
final class MarketTrade {
    private MarketTrade() {}

    /** Spurs the bound Bank Card in the offhand can pay, or -1 without one. */
    static long bankBalance(ServerPlayer player) {
        BankAccount account = CoinChange.offhandCard(player);
        if (account == null) {
            return -1;
        }
        try {
            return Math.max(0, account.getMaxWithdrawal());
        } catch (Exception | LinkageError e) {
            return -1;
        }
    }

    static void buy(ServerPlayer player, int containerId, int itemId, int lots) {
        if (!(player.containerMenu instanceof MarketMenu menu) || menu.containerId != containerId
                || !menu.stillValid(player) || !Market.isOpen() || !CoinChange.ready()) {
            return;
        }
        Item item = BuiltInRegistries.ITEM.byId(itemId);
        Market.Offer offer = null;
        for (Market.Stock stock : Market.stocks()) {
            offer = stock.byItem().get(item);
            if (offer != null) {
                break;
            }
        }
        if (offer == null || !MarketDiscovery.has(player, item)) {
            return;
        }
        int maxStack = new ItemStack(item).getMaxStackSize();
        int n = Math.max(1, Math.min(lots, MarketPrices.lotsPerStack(offer.lot(), maxStack)));
        int count = offer.lot().count() * n;
        long price = offer.lot().price() * n;

        Inventory inv = player.getInventory();
        if (room(inv, item) < count) {
            tell(player, Component.translatable("message.mintmachine_economy.market.no_room"), false);
            return;
        }
        long pocket = CoinChange.valueOf(CoinChange.countCoins(inv));
        BankAccount account = CoinChange.offhandCard(player);
        long bank = 0;
        if (account != null) {
            try {
                bank = Math.max(0, account.getMaxWithdrawal());
            } catch (Exception | LinkageError e) {
                account = null;
            }
        }
        if (pocket + bank < price) {
            tell(player, Component.translatable("message.mintmachine_economy.market.too_poor",
                    CoinChange.fmt(price), CoinChange.fmt(pocket + bank)), false);
            return;
        }
        if (pocket >= price) {
            CoinChange.recompose(player, pocket - price);
        } else {
            if (account == null || !CoinChange.withdraw(account, price - pocket)) {
                tell(player, Component.translatable("message.mintmachine_economy.market.bank_failed"), false);
                return;
            }
            CoinChange.recompose(player, 0);
        }

        int left = count;
        while (left > 0) {
            int give = Math.min(left, maxStack);
            inv.placeItemBackInInventory(new ItemStack(item, give));
            left -= give;
        }
        inv.setChanged();
        syncInventory(player);
        player.level().playSound(null, player.blockPosition(), SoundEvents.ITEM_PICKUP, SoundSource.PLAYERS, 0.4f,
                1.4f);
        tell(player, Component.translatable("message.mintmachine_economy.market.bought", count,
                new ItemStack(item).getHoverName(), CoinChange.fmt(price)), true);
        PacketDistributor.sendToPlayer(player, new MarketPayloads.Balance(containerId, bankBalance(player)));
        if (EconomySettings.get().changeDebug) {
            MintMachineEconomy.LOG.info(Market.LOG + "{} bought {} {} for {} (pocket {}, bank {})",
                    player.getGameProfile().getName(), count, BuiltInRegistries.ITEM.getKey(item),
                    CoinChange.fmt(price), CoinChange.fmt(pocket), account != null ? CoinChange.fmt(bank) : "-");
        }
    }

    /**
     * The market screen has no slots, so the game doesn't send inventory changes while it's open (the coins shown
     * would be out of date): send the main inventory and hotbar straight to the player's own inventory.
     */
    private static void syncInventory(ServerPlayer player) {
        Inventory inv = player.getInventory();
        for (int i = 0; i < CoinChange.MAIN; i++) {
            player.connection.send(new ClientboundContainerSetSlotPacket(-2, 0, i, inv.getItem(i).copy()));
        }
    }

    /** How many of item fit in the main inventory and hotbar. */
    private static int room(Inventory inv, Item item) {
        ItemStack probe = new ItemStack(item);
        int max = probe.getMaxStackSize();
        int room = 0;
        for (int i = 0; i < CoinChange.MAIN; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) {
                room += max;
            } else if (ItemStack.isSameItemSameComponents(s, probe)) {
                room += Math.max(0, max - s.getCount());
            }
        }
        return room;
    }

    private static void tell(ServerPlayer player, Component text, boolean good) {
        player.displayClientMessage(text.copy().withStyle(good ? ChatFormatting.GOLD : ChatFormatting.RED), true);
    }
}
