package com.mintmachine.economy;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.wdiscute.starcatcher.data.CaughtFishInfo;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;
import tfar.shippingbin.ShippingBin;
import tfar.shippingbin.client.ModClient;
import tfar.shippingbin.trades.Trade;
import tfar.shippingbin.trades.TradeManager;

/**
 * While a Shipping Bin is open, item tooltips show what the item sells for, from the bin's own trade list (so they
 * always match the pay), including the bonus for golden and big Starcatcher fish ({@link FishBonus}); Shift shows the
 * exact value and where the price came from. On joining a server, the player's copy of the trade list is filled from
 * the price file until the server's prices arrive ({@link ClientPrices}). Only loaded in the player's game. Ported from
 * the pack's shipping_tooltips.js.
 */
final class ShippingTooltips {
    private ShippingTooltips() {}

    private static final String BIN_SCREEN = "tfar.shippingbin.client.ShippingBinScreen";

    static void register(IEventBus game) {
        game.addListener(ShippingTooltips::onLoggingIn);
        game.addListener(EventPriority.LOW, ShippingTooltips::onTooltip);
    }

    private static Path priceFile() {
        return EconomySettings.folder().resolve("shipping_prices.json");
    }

    private static JsonObject readTrades() {
        Path p = priceFile();
        if (!Files.exists(p)) {
            return null;
        }
        try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            JsonObject o = JsonParser.parseReader(r).getAsJsonObject();
            return o.has("trades") ? o.getAsJsonObject("trades") : null;
        } catch (Exception e) {
            MintMachineEconomy.LOG.warn(ShippingValues.LOG + "Could not read {}: {}", p, e.toString());
            return null;
        }
    }

    private static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        if (ClientPrices.hasPrices()) {
            return;
        }
        try {
            JsonObject trades = readTrades();
            if (trades == null) {
                MintMachineEconomy.LOG.warn(ShippingValues.LOG
                        + "No price file at config/{}/shipping_prices.json; prices only show in singleplayer",
                        EconomySettings.FOLDER);
                return;
            }
            ClientPrices.fillFromFile(trades);
        } catch (RuntimeException | LinkageError e) {
            MintMachineEconomy.LOG.warn(ShippingValues.LOG + "Could not load the price file: {}", e.toString());
        }
    }

    // ------------------------------------------------------------------------------------------ details on Shift
    /** The price file's details, read once per Shipping Bin screen the first time Shift is held (it's ~4 MB). */
    private static JsonObject fileDetails;
    private static Screen detailsScreen;

    private static JsonObject fileDetails(Screen screen) {
        if (detailsScreen != screen) {
            detailsScreen = screen;
            fileDetails = readTrades();
        }
        return fileDetails;
    }

    private static boolean isBinScreen(Screen screen) {
        for (Class<?> c = screen == null ? null : screen.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getName().equals(BIN_SCREEN)) {
                return true;
            }
        }
        return false;
    }

    private static Map<ResourceLocation, Trade> trades() {
        TradeManager m = null;
        try {
            m = ShippingBin.getTradeManager();
        } catch (RuntimeException ignored) {
            // no single player list
        }
        if (m == null) {
            m = ModClient.getTradeManager();
        }
        return m.getTrades();
    }

    // ------------------------------------------------------------------------------------------ fish
    /** Starcatcher's caught-fish component, looked up on first use (null without Starcatcher). */
    private static final class FishComponent {
        static final DataComponentType<?> TYPE =
                BuiltInRegistries.DATA_COMPONENT_TYPE.get(ResourceLocation.parse("starcatcher:caught_fish_info"));
    }

    private static CaughtFishInfo fishInfo(ItemStack stack) {
        DataComponentType<?> type = FishComponent.TYPE;
        if (type == null) {
            return null;
        }
        return stack.get(type) instanceof CaughtFishInfo info ? info : null;
    }

    // ------------------------------------------------------------------------------------------ tooltip
    private static void onTooltip(ItemTooltipEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (!isBinScreen(mc.screen)) {
            return;
        }
        ItemStack stack = event.getItemStack();
        if (stack.isEmpty()) {
            return;
        }
        List<Component> lines = new ArrayList<>();
        try {
            lines(stack, mc.screen, lines);
        } catch (RuntimeException | LinkageError e) {
            return;
        }
        event.getToolTip().addAll(lines);
    }

    private static void lines(ItemStack stack, Screen screen, List<Component> out) {
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        Map<ResourceLocation, Trade> trades = trades();
        if (trades.isEmpty()) {
            out.add(Component.literal("Shipping Bin prices not loaded").withStyle(ChatFormatting.GRAY));
            return;
        }
        Trade trade = trades.get(ShippingBinBridge.tradeId(id));
        if (trade == null) {
            out.add(Component.literal("Can't be shipped").withStyle(ChatFormatting.GRAY));
            return;
        }
        int batch = trade.input().count();
        ItemStack pay = trade.output();
        String coin = Coins.idOf(pay);
        int coinValue = Coins.valueOf(coin);

        CaughtFishInfo info = fishInfo(stack);
        double bonus = FishBonus.bonusOf(info);
        if (info != null && bonus > 1) {
            long prize = Math.round((double) coinValue * pay.getCount() / batch * bonus * stack.getCount());
            if (prize >= 1) {
                String text = "Ships for " + spurs(prize) + (stack.getCount() > 1 ? " for the stack" : "");
                out.add(Component.literal(text).withStyle(ChatFormatting.GOLD));
                String why = info.golden()
                        ? "Golden fish: x" + trim(bonus)
                        : "Top " + (int) Math.max(1, Math.ceil(info.percentile())) + "% by size: x" + trim(bonus);
                out.add(Component.literal(why).withStyle(ChatFormatting.YELLOW));
                return;
            }
        }
        String ships = "Ships for " + coins(coin, pay.getCount()) + (batch == 1 ? " each" : " per " + batch);
        out.add(Component.literal(ships).withStyle(ChatFormatting.GOLD));
        if (Screen.hasShiftDown()) {
            double worth = Double.NaN;
            String from = null;
            if (ClientPrices.hasPrices()) {
                worth = ClientPrices.value(id);
                from = ClientPrices.source(id);
            } else {
                JsonObject d = fileDetails(screen);
                JsonArray e = d != null && d.has(id) ? d.getAsJsonArray(id) : null;
                if (e != null && e.size() >= 5) {
                    worth = e.get(3).getAsDouble();
                    from = e.get(4).getAsString();
                }
            }
            if (!Double.isNaN(worth)) {
                out.add(Component.literal("Worth " + trim(worth) + " spurs").withStyle(ChatFormatting.DARK_GRAY));
                out.add(Component.literal("From: " + from).withStyle(ChatFormatting.DARK_GRAY));
            }
        } else {
            out.add(Component.literal("Hold Shift for price details").withStyle(ChatFormatting.DARK_GRAY));
        }
        int count = stack.getCount();
        if (count > 1) {
            int sets = count / batch;
            if (sets > 0) {
                int left = count - sets * batch;
                long paid = (long) sets * pay.getCount();
                String worthText = paid * coinValue >= 64 && coinValue < 64
                        ? " (worth " + spurs(paid * coinValue) + ")"
                        : "";
                String text = "This stack: " + coins(coin, paid) + worthText
                        + (left > 0 ? ", " + left + " left over" : "");
                out.add(Component.literal(text).withStyle(ChatFormatting.GRAY));
            } else {
                out.add(Component.literal("Needs " + batch + " to sell").withStyle(ChatFormatting.GRAY));
            }
        }
    }

    private static String coins(String id, long n) {
        Coins.Coin c = Coins.byId(id);
        if (c == null) {
            return n + " " + id;
        }
        return n + " " + (n == 1 ? c.singular() : c.plural());
    }

    /** A spur total in coins, largest first: "1 Cog, 3 Bevels". */
    private static String spurs(long total) {
        List<String> parts = new ArrayList<>();
        for (Coins.Coin c : Coins.LARGEST_FIRST) {
            if (total <= 0) {
                break;
            }
            long n = total / c.value();
            if (n > 0) {
                parts.add(n + " " + (n == 1 ? c.singular() : c.plural()));
                total -= n * c.value();
            }
        }
        return String.join(", ", parts);
    }

    private static String trim(double v) {
        double r = Math.round(v * 1000) / 1000.0;
        return r == Math.rint(r) ? String.valueOf((long) r) : String.valueOf(r);
    }
}
