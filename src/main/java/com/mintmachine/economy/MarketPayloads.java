package com.mintmachine.economy;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** The market screen's two messages: a purchase (player to server) and the bank card balance after it. */
final class MarketPayloads {
    private MarketPayloads() {}

    /** Buy lots of item (by registry id) in the open market screen containerId. */
    record Buy(int containerId, int item, int lots) implements CustomPacketPayload {
        static final Type<Buy> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(MintMachineEconomy.MOD_ID, "market_buy"));
        static final StreamCodec<RegistryFriendlyByteBuf, Buy> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Buy::containerId, ByteBufCodecs.VAR_INT, Buy::item, ByteBufCodecs.VAR_INT,
                Buy::lots, Buy::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** The bank card balance (or -1 without a card) for the open market screen containerId. */
    record Balance(int containerId, long bank) implements CustomPacketPayload {
        static final Type<Balance> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(MintMachineEconomy.MOD_ID, "market_balance"));
        static final StreamCodec<RegistryFriendlyByteBuf, Balance> CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Balance::containerId, ByteBufCodecs.VAR_LONG, Balance::bank, Balance::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    static void register(IEventBus modBus) {
        modBus.addListener(MarketPayloads::onRegister);
    }

    private static void onRegister(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1");
        registrar.playToServer(Buy.TYPE, Buy.CODEC, MarketPayloads::onBuy);
        registrar.playToClient(Balance.TYPE, Balance.CODEC, MarketPayloads::onBalance);
    }

    private static void onBuy(Buy buy, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                MarketTrade.buy(player, buy.containerId(), buy.item(), buy.lots());
            }
        });
    }

    private static void onBalance(Balance balance, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player().containerMenu instanceof MarketMenu menu
                    && menu.containerId == balance.containerId()) {
                menu.bank = balance.bank();
            }
        });
    }
}
