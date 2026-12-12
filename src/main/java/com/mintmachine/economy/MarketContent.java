package com.mintmachine.economy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.Supplier;

import com.google.common.collect.ImmutableSet;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.registries.Registries;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

/**
 * Everything the market adds to the game: the Market Stall, the four job site blocks and their villager professions,
 * the market screen's menu, what each player has discovered, and the recipe condition that switches the recipes off
 * where the market is off. All of it is registered whether or not the market is on, so a player's game and a server
 * always agree on what exists.
 */
final class MarketContent {
    private MarketContent() {}

    static final String ID = MintMachineEconomy.MOD_ID;

    static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(ID);
    static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(ID);
    static final DeferredRegister<PoiType> POI = DeferredRegister.create(Registries.POINT_OF_INTEREST_TYPE, ID);
    static final DeferredRegister<VillagerProfession> PROFESSIONS =
            DeferredRegister.create(Registries.VILLAGER_PROFESSION, ID);
    static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, ID);
    static final DeferredRegister<AttachmentType<?>> ATTACHMENTS =
            DeferredRegister.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, ID);
    static final DeferredRegister<MapCodec<? extends ICondition>> CONDITIONS =
            DeferredRegister.create(NeoForgeRegistries.Keys.CONDITION_CODECS, ID);

    private static BlockBehaviour.Properties stallProps() {
        return BlockBehaviour.Properties.of().mapColor(MapColor.WOOD).strength(2.5f).sound(SoundType.WOOD)
                .ignitedByLava();
    }

    /** One job site: its block, item, place of interest and villager profession. */
    record Job(String profession, DeferredBlock<MarketBlock> block, DeferredItem<BlockItem> item,
            DeferredHolder<PoiType, PoiType> poi, DeferredHolder<VillagerProfession, VillagerProfession> villager) {}

    static final DeferredBlock<MarketBlock> MARKET_STALL =
            BLOCKS.register("market_stall", () -> new MarketBlock("", stallProps()));
    static final DeferredItem<BlockItem> MARKET_STALL_ITEM = ITEMS.registerSimpleBlockItem(MARKET_STALL);

    static final Job ENGINEER = job("engineer", "engineer_bench", () -> SoundEvents.VILLAGER_WORK_TOOLSMITH);
    static final Job TECHNICIAN = job("technician", "technician_desk", () -> SoundEvents.VILLAGER_WORK_CARTOGRAPHER);
    static final Job GROCER = job("grocer", "grocer_crate", () -> SoundEvents.VILLAGER_WORK_FARMER);
    static final Job ARCANIST = job("arcanist", "arcanist_table", () -> SoundEvents.VILLAGER_WORK_CLERIC);
    static final List<Job> JOBS = List.of(ENGINEER, TECHNICIAN, GROCER, ARCANIST);

    private static Job job(String profession, String blockName, Supplier<SoundEvent> sound) {
        DeferredBlock<MarketBlock> block = BLOCKS.register(blockName, () -> new MarketBlock(profession, stallProps()));
        DeferredItem<BlockItem> item = ITEMS.registerSimpleBlockItem(block);
        DeferredHolder<PoiType, PoiType> poi = POI.register(profession,
                () -> new PoiType(ImmutableSet.copyOf(block.get().getStateDefinition().getPossibleStates()), 1, 1));
        DeferredHolder<VillagerProfession, VillagerProfession> villager = PROFESSIONS.register(profession,
                () -> new VillagerProfession(profession, h -> h.is(poi.getKey()), h -> h.is(poi.getKey()),
                        ImmutableSet.of(), ImmutableSet.of(), sound.get()));
        return new Job(profession, block, item, poi, villager);
    }

    static final DeferredHolder<MenuType<?>, MenuType<MarketMenu>> MARKET_MENU =
            MENUS.register("market", () -> IMenuTypeExtension.create(MarketMenu::fromNetwork));

    /** Item ids a player has had in their inventory (only items the market sells are noted). */
    static final Supplier<AttachmentType<HashSet<String>>> DISCOVERED = ATTACHMENTS.register("discovered",
            () -> AttachmentType.builder(() -> new HashSet<String>())
                    .serialize(Codec.STRING.listOf().xmap(HashSet::new, ArrayList::new))
                    .copyOnDeath()
                    .build());

    static final Supplier<MapCodec<MarketCondition>> MARKET_CONDITION =
            CONDITIONS.register("market_enabled", () -> MarketCondition.CODEC);

    static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        POI.register(modBus);
        PROFESSIONS.register(modBus);
        MENUS.register(modBus);
        ATTACHMENTS.register(modBus);
        CONDITIONS.register(modBus);
        modBus.addListener(MarketContent::onCreativeTabs);
    }

    private static void onCreativeTabs(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) {
            event.accept(MARKET_STALL_ITEM.get());
            for (Job j : JOBS) {
                event.accept(j.item().get());
            }
        }
    }

    /** The job site's profession path for a villager profession of this mod, or null. */
    static Job jobOf(VillagerProfession profession) {
        for (Job j : JOBS) {
            if (j.villager().get() == profession) {
                return j;
            }
        }
        return null;
    }

    static Item stallItem() {
        return MARKET_STALL_ITEM.get();
    }
}
