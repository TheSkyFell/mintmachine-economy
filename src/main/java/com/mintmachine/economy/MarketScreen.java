package com.mintmachine.economy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.lwjgl.glfw.GLFW;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * The market screen: a tab per vendor along the top, a search box, and the vendor's items in a scrolling list with
 * their price. Click buys one lot, shift-click buys as many lots as make a stack. The bottom line shows the coins in
 * the inventory, the bank card balance, and how many of the vendor's items are still to discover. Drawn without
 * textures, in the colours of vanilla containers.
 */
public final class MarketScreen extends AbstractContainerScreen<MarketMenu> {
    private static final int W = 256;
    private static final int H = 208;
    private static final int TAB = 22;
    private static final int ROW = 18;
    private static final int ROWS = 7;
    private static final int LIST_X = 8;
    private static final int LIST_Y = 52;
    private static final int LIST_W = W - 16 - 8;

    private static final int BG = 0xFFC6C6C6;
    private static final int LIGHT = 0xFFFFFFFF;
    private static final int DARK = 0xFF555555;
    private static final int SLOT = 0xFF8B8B8B;
    private static final int TEXT = 0xFF404040;

    static void register(IEventBus modBus) {
        modBus.addListener(MarketScreen::onRegisterScreens);
    }

    private static void onRegisterScreens(RegisterMenuScreensEvent event) {
        event.register(MarketContent.MARKET_MENU.get(), MarketScreen::new);
    }

    private int vendor;
    private int scroll;
    private EditBox search;
    private final List<MarketMenu.OfferView> shown = new ArrayList<>();

    public MarketScreen(MarketMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = W;
        this.imageHeight = H;
        this.vendor = Math.min(Math.max(0, menu.startVendor), Math.max(0, menu.vendors.size() - 1));
    }

    @Override
    protected void init() {
        super.init();
        search = new EditBox(font, leftPos + W - 8 - 100, topPos + 33, 100, 12,
                Component.translatable("gui.mintmachine_economy.market.search"));
        search.setHint(Component.translatable("gui.mintmachine_economy.market.search")
                .withStyle(ChatFormatting.DARK_GRAY));
        search.setResponder(s -> refilter());
        search.setMaxLength(50);
        addRenderableWidget(search);
        refilter();
    }

    private MarketMenu.VendorView current() {
        return menu.vendors.isEmpty() ? null : menu.vendors.get(vendor);
    }

    private void refilter() {
        shown.clear();
        MarketMenu.VendorView v = current();
        if (v == null) {
            return;
        }
        String q = search == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
        List<MarketMenu.OfferView> all = new ArrayList<>(v.offers());
        all.sort((a, b) -> name(a).compareToIgnoreCase(name(b)));
        for (MarketMenu.OfferView o : all) {
            if (q.isEmpty() || name(o).toLowerCase(Locale.ROOT).contains(q)
                    || BuiltInRegistries.ITEM.getKey(o.item()).toString().contains(q)) {
                shown.add(o);
            }
        }
        scroll = Math.max(0, Math.min(scroll, maxScroll()));
    }

    private static String name(MarketMenu.OfferView o) {
        return new ItemStack(o.item()).getHoverName().getString();
    }

    private int maxScroll() {
        return Math.max(0, shown.size() - ROWS);
    }

    private long pocket() {
        return CoinChange.ready() && minecraft != null && minecraft.player != null
                ? CoinChange.valueOf(CoinChange.countCoins(minecraft.player.getInventory()))
                : 0;
    }

    private static String money(long spurs) {
        return String.format(Locale.ROOT, "%,d¤", spurs);
    }

    // ------------------------------------------------------------------------------------------ drawing

    private static void panel(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, BG);
        g.fill(x, y, x + w - 1, y + 1, LIGHT);
        g.fill(x, y, x + 1, y + h - 1, LIGHT);
        g.fill(x + 1, y + h - 1, x + w, y + h, DARK);
        g.fill(x + w - 1, y + 1, x + w, y + h, DARK);
    }

    private static void inset(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, SLOT);
        g.fill(x, y, x + w - 1, y + 1, DARK);
        g.fill(x, y, x + 1, y + h - 1, DARK);
        g.fill(x + 1, y + h - 1, x + w, y + h, LIGHT);
        g.fill(x + w - 1, y + 1, x + w, y + h, LIGHT);
    }

    private int tabsPerRow() {
        return (W - 8) / (TAB + 2);
    }

    private int tabX(int i) {
        return leftPos + 4 + (i % tabsPerRow()) * (TAB + 2);
    }

    private int tabY(int i) {
        return topPos + 4 + (i / tabsPerRow()) * (TAB + 2);
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        panel(g, leftPos, topPos, W, H);
        for (int i = 0; i < menu.vendors.size(); i++) {
            int x = tabX(i);
            int y = tabY(i);
            if (i == vendor) {
                g.fill(x - 1, y - 1, x + TAB + 1, y + TAB + 1, 0xFF2E7D5B);
                inset(g, x, y, TAB, TAB);
            } else {
                panel(g, x, y, TAB, TAB);
            }
            g.renderItem(new ItemStack(menu.vendors.get(i).icon()), x + 3, y + 3);
        }
        inset(g, leftPos + LIST_X - 1, topPos + LIST_Y - 1, LIST_W + 2, ROWS * ROW + 2);
        // scroll bar
        int barX = leftPos + LIST_X + LIST_W + 3;
        inset(g, barX, topPos + LIST_Y - 1, 6, ROWS * ROW + 2);
        int max = maxScroll();
        if (max > 0) {
            int track = ROWS * ROW - 15;
            int knob = topPos + LIST_Y + (int) ((long) track * scroll / max);
            panel(g, barX + 1, knob, 4, 15);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        // drawn in render(), where the absolute positions are at hand
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        MarketMenu.VendorView v = current();
        int tabsBottom = tabY(Math.max(0, menu.vendors.size() - 1)) + TAB;
        g.drawString(font, v == null ? title : v.name(), leftPos + 8, topPos + 36, TEXT, false);
        if (tabsBottom > topPos + 31) {
            // more than one row of tabs: nothing else fits above the list, so the search box moves along
            search.setY(tabsBottom + 3);
        }

        long pocket = pocket();
        long bank = menu.bank;
        long budget = pocket + Math.max(0, bank);
        int hovered = -1;
        for (int r = 0; r < ROWS; r++) {
            int i = scroll + r;
            if (i >= shown.size()) {
                break;
            }
            MarketMenu.OfferView o = shown.get(i);
            int x = leftPos + LIST_X;
            int y = topPos + LIST_Y + r * ROW;
            boolean over = mouseX >= x && mouseX < x + LIST_W && mouseY >= y && mouseY < y + ROW;
            if (over) {
                hovered = i;
                g.fill(x, y, x + LIST_W, y + ROW, 0x40FFFFFF);
            }
            ItemStack stack = new ItemStack(o.item());
            g.renderItem(stack, x + 1, y + 1);
            String price = (o.count() > 1 ? o.count() + " for " : "") + money(o.price());
            int priceW = font.width(price);
            int nameW = LIST_W - 22 - priceW - 8;
            String name = font.plainSubstrByWidth(stack.getHoverName().getString(), nameW);
            g.drawString(font, name, x + 20, y + 5, 0xFFFFFFFF, true);
            g.drawString(font, price, x + LIST_W - priceW - 4, y + 5, o.price() <= budget ? 0xFFFFE070 : 0xFFB0B0B0,
                    true);
        }
        if (v != null && shown.isEmpty()) {
            Component empty = Component.translatable(v.offers().isEmpty()
                    ? "gui.mintmachine_economy.market.nothing_yet" : "gui.mintmachine_economy.market.no_match");
            g.drawWordWrap(font, empty, leftPos + LIST_X + 6, topPos + LIST_Y + 8, LIST_W - 12, 0xFFE0E0E0);
        }

        // bottom line
        int by = topPos + LIST_Y + ROWS * ROW + 6;
        String coins = Component.translatable("gui.mintmachine_economy.market.coins", money(pocket)).getString();
        String card = bank >= 0
                ? Component.translatable("gui.mintmachine_economy.market.card", money(bank)).getString()
                : Component.translatable("gui.mintmachine_economy.market.no_card").getString();
        g.drawString(font, coins + "   " + card, leftPos + 8, by, TEXT, false);
        if (v != null && v.hidden() > 0) {
            g.drawString(font, Component.translatable("gui.mintmachine_economy.market.hidden", v.hidden()),
                    leftPos + 8, by + 11, 0xFF606060, false);
        }

        // tooltips
        for (int i = 0; i < menu.vendors.size(); i++) {
            int x = tabX(i);
            int y = tabY(i);
            if (mouseX >= x && mouseX < x + TAB && mouseY >= y && mouseY < y + TAB) {
                MarketMenu.VendorView tv = menu.vendors.get(i);
                List<Component> lines = new ArrayList<>();
                lines.add(tv.name());
                lines.add(Component.translatable("gui.mintmachine_economy.market.tab_count", tv.offers().size(),
                        tv.offers().size() + tv.hidden()).withStyle(ChatFormatting.GRAY));
                g.renderComponentTooltip(font, lines, mouseX, mouseY);
            }
        }
        if (hovered >= 0) {
            MarketMenu.OfferView o = shown.get(hovered);
            ItemStack stack = new ItemStack(o.item());
            List<Component> lines = new ArrayList<>(Screen.getTooltipFromItem(Minecraft.getInstance(), stack));
            lines.add(Component.translatable("gui.mintmachine_economy.market.buy_one", o.count(),
                    money(o.price()), MarketPrices.describe(o.price())).withStyle(ChatFormatting.GOLD));
            int lots = MarketPrices.lotsPerStack(new MarketPrices.Lot(o.count(), o.price()), stack.getMaxStackSize());
            if (lots > 1) {
                lines.add(Component.translatable("gui.mintmachine_economy.market.buy_stack", o.count() * lots,
                        money(o.price() * lots)).withStyle(ChatFormatting.YELLOW));
            }
            if (o.price() > budget) {
                lines.add(Component.translatable("gui.mintmachine_economy.market.cant_afford")
                        .withStyle(ChatFormatting.RED));
            }
            g.renderComponentTooltip(font, lines, mouseX, mouseY);
        }
    }

    // ------------------------------------------------------------------------------------------ input

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        for (int i = 0; i < menu.vendors.size(); i++) {
            int x = tabX(i);
            int y = tabY(i);
            if (mouseX >= x && mouseX < x + TAB && mouseY >= y && mouseY < y + TAB) {
                if (vendor != i) {
                    vendor = i;
                    scroll = 0;
                    refilter();
                    playClick();
                }
                return true;
            }
        }
        int x = leftPos + LIST_X;
        int y = topPos + LIST_Y;
        if (button == 0 && mouseX >= x && mouseX < x + LIST_W && mouseY >= y && mouseY < y + ROWS * ROW) {
            int i = scroll + (int) ((mouseY - y) / ROW);
            if (i >= 0 && i < shown.size()) {
                MarketMenu.OfferView o = shown.get(i);
                int lots = hasShiftDown()
                        ? MarketPrices.lotsPerStack(new MarketPrices.Lot(o.count(), o.price()),
                                new ItemStack(o.item()).getMaxStackSize())
                        : 1;
                PacketDistributor.sendToServer(new MarketPayloads.Buy(menu.containerId,
                        BuiltInRegistries.ITEM.getId(o.item()), lots));
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private void playClick() {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance
                .forUI(SoundEvents.UI_BUTTON_CLICK, 1.0f));
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY != 0) {
            scroll = Math.max(0, Math.min(maxScroll(), scroll - (int) Math.signum(scrollY)));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (search.isFocused() && (search.keyPressed(keyCode, scanCode, modifiers) || search.canConsumeInput())) {
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}
