package com.mintmachine.economy;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

/**
 * Create: Mint &amp; Machine - Economy. Parts, each a port of one of the modpack's KubeJS scripts:
 * <ul>
 * <li>{@link VillagerCoins}: villagers and wandering traders trade in Numismatics coins.</li>
 * <li>{@link ShippingValues} and {@link ShippingPack}: a Shipping Bin sell price for every item, sent to players by
 * {@link PriceSync}.</li>
 * <li>{@link CoinChange}: change for coins at villagers and shops, and bank cards at villagers.</li>
 * <li>{@link FishBonus}: golden and big Starcatcher fish sell for more.</li>
 * <li>{@link ShippingTooltips}: Shipping Bin prices in item tooltips while a bin is open.</li>
 * <li>{@link TradeDrops}: items no villager offers (villager_trades in settings.json).</li>
 * <li>{@link Market}: a market for single player, at the Market Stall and four new villagers (market in
 * settings.json; off on dedicated servers unless set otherwise).</li>
 * <li>Coin exchange recipes (data in this jar): 8 Spurs = 1 Bevel, 2 Bevels = 1 Sprocket, 4 Sprockets = 1 Cog,
 * 8 Cogs = 1 Crown, 8 Crowns = 1 Sun, both ways.</li>
 * </ul>
 * Settings are in config/mintmachine_economy/settings.json.
 */
@Mod(MintMachineEconomy.MOD_ID)
public final class MintMachineEconomy {
    public static final String MOD_ID = "mintmachine_economy";
    static final Logger LOG = LogUtils.getLogger();

    public MintMachineEconomy(IEventBus modBus) {
        EconomySettings.reload();
        modBus.addListener(ShippingPack::onAddPackFinders);
        MarketContent.register(modBus);
        MarketPayloads.register(modBus);

        IEventBus game = NeoForge.EVENT_BUS;
        game.addListener(EconomySettings::onServerAboutToStart);
        game.addListener(ShippingValues::onServerStarted);
        PriceSync.register(modBus, game);
        if (FMLEnvironment.dist.isClient()) {
            ClientPrices.register(game);
            ShippingTooltips.register(game);
            MarketScreen.register(modBus);
        }
        VillagerCoins.register(game);
        CoinChange.register(game);
        TradeDrops.register(game);
        MarketDiscovery.register(game);
        MarketVillagers.register(game);
        game.addListener((ServerStoppedEvent e) -> Market.clear());
        if (ModList.get().isLoaded("starcatcher")) {
            FishBonus.register(game);
        }
    }
}
