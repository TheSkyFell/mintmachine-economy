package com.mintmachine.economy;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * The market screen's menu. It has no slots: it carries what the player may buy (sent once when the screen opens) and
 * the balance of the bank card in their offhand. Buying goes through {@link MarketTrade}.
 */
public final class MarketMenu extends AbstractContainerMenu {
    /** What one vendor shows this player: the discovered items, and how many more are still to discover. */
    record VendorView(String id, String nameKey, String fallbackName, Item icon, int hidden, List<OfferView> offers) {
        Component name() {
            return Component.translatableWithFallback(nameKey, fallbackName);
        }
    }

    /** One purchase as shown: count of item for price spurs. */
    record OfferView(Item item, int count, long price) {}

    final BlockPos pos;
    final List<VendorView> vendors;
    final int startVendor;
    /** Spurs the bound Bank Card in the offhand can pay, or -1 without one. Updated after each purchase. */
    long bank;

    MarketMenu(int containerId, BlockPos pos, List<VendorView> vendors, int startVendor, long bank) {
        super(MarketContent.MARKET_MENU.get(), containerId);
        this.pos = pos;
        this.vendors = vendors;
        this.startVendor = startVendor;
        this.bank = bank;
    }

    static MarketMenu fromNetwork(int containerId, Inventory inventory, RegistryFriendlyByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        int start = buf.readVarInt();
        long bank = buf.readLong();
        int n = buf.readVarInt();
        List<VendorView> vendors = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            String id = buf.readUtf();
            String key = buf.readUtf();
            String fallback = buf.readUtf();
            Item icon = BuiltInRegistries.ITEM.byId(buf.readVarInt());
            int hidden = buf.readVarInt();
            int m = buf.readVarInt();
            List<OfferView> offers = new ArrayList<>(m);
            for (int j = 0; j < m; j++) {
                offers.add(new OfferView(BuiltInRegistries.ITEM.byId(buf.readVarInt()), buf.readVarInt(),
                        buf.readVarLong()));
            }
            vendors.add(new VendorView(id, key, fallback, icon, hidden, List.copyOf(offers)));
        }
        return new MarketMenu(containerId, pos, List.copyOf(vendors), start, bank);
    }

    private static void write(RegistryFriendlyByteBuf buf, BlockPos pos, List<VendorView> vendors, int start,
            long bank) {
        buf.writeBlockPos(pos);
        buf.writeVarInt(start);
        buf.writeLong(bank);
        buf.writeVarInt(vendors.size());
        for (VendorView v : vendors) {
            buf.writeUtf(v.id());
            buf.writeUtf(v.nameKey());
            buf.writeUtf(v.fallbackName());
            buf.writeVarInt(BuiltInRegistries.ITEM.getId(v.icon()));
            buf.writeVarInt(v.hidden());
            buf.writeVarInt(v.offers().size());
            for (OfferView o : v.offers()) {
                buf.writeVarInt(BuiltInRegistries.ITEM.getId(o.item()));
                buf.writeVarInt(o.count());
                buf.writeVarLong(o.price());
            }
        }
    }

    /** Opens the market for a player at a stall or job site (profession "" for the stall). */
    static void open(ServerPlayer player, BlockPos pos, String profession) {
        if (!Market.enabledOn(player.server)) {
            player.displayClientMessage(Component.translatable("message.mintmachine_economy.market.closed")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        if (!Market.isOpen() || Market.stocks().isEmpty()) {
            player.displayClientMessage(Component.translatable("message.mintmachine_economy.market.no_stock")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        List<VendorView> views = new ArrayList<>();
        int start = -1;
        for (Market.Stock stock : Market.stocks()) {
            if (stock.offers().isEmpty()) {
                continue;
            }
            List<OfferView> offers = new ArrayList<>();
            for (Market.Offer o : stock.offers()) {
                if (MarketDiscovery.has(player, o.item())) {
                    offers.add(new OfferView(o.item(), o.lot().count(), o.lot().price()));
                }
            }
            MarketVendor v = stock.vendor();
            if (start < 0 && !profession.isEmpty() && v.villager().equals(profession)) {
                start = views.size();
            }
            Item icon = iconOf(v, stock);
            views.add(new VendorView(v.id(), Market.nameKey(v), v.name(), icon, stock.offers().size() - offers.size(),
                    List.copyOf(offers)));
        }
        if (views.isEmpty()) {
            player.displayClientMessage(Component.translatable("message.mintmachine_economy.market.no_stock")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        final int first = Math.max(0, start);
        final long bank = MarketTrade.bankBalance(player);
        final List<VendorView> sent = List.copyOf(views);
        player.openMenu(new SimpleMenuProvider((id, inv, p) -> new MarketMenu(id, pos, sent, first, bank),
                Component.translatable("container.mintmachine_economy.market")),
                buf -> write(buf, pos, sent, first, bank));
    }

    private static Item iconOf(MarketVendor vendor, Market.Stock stock) {
        ResourceLocation rl = ResourceLocation.tryParse(vendor.icon());
        if (rl != null && BuiltInRegistries.ITEM.containsKey(rl)) {
            return BuiltInRegistries.ITEM.get(rl);
        }
        return stock.offers().isEmpty() ? Items.EMERALD : stock.offers().get(0).item();
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }

    @Override
    public boolean stillValid(Player player) {
        return player.level().getBlockState(pos).getBlock() instanceof MarketBlock
                && player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) <= 64;
    }
}
