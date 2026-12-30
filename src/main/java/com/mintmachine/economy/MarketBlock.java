package com.mintmachine.economy;

import java.util.List;

import com.mojang.serialization.MapCodec;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;

/**
 * The Market Stall (profession "") and the four job site blocks. Right-clicking one opens the market, at the vendor
 * of the block's villager for a job site. Where the market is off it only says so.
 */
public class MarketBlock extends HorizontalDirectionalBlock {
    /** engineer, technician, grocer or arcanist; empty for the Market Stall. */
    private final String profession;

    private static final MapCodec<MarketBlock> CODEC = simpleCodec(p -> new MarketBlock("", p));

    public MarketBlock(String profession, Properties properties) {
        super(properties);
        this.profession = profession;
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
    }

    @Override
    protected MapCodec<? extends HorizontalDirectionalBlock> codec() {
        return CODEC;
    }

    String profession() {
        return profession;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
            BlockHitResult hit) {
        if (level.isClientSide()) {
            return InteractionResult.SUCCESS;
        }
        if (player instanceof ServerPlayer sp) {
            MarketMenu.open(sp, pos, profession);
        }
        return InteractionResult.CONSUME;
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> tooltip,
            TooltipFlag flag) {
        String key = profession.isEmpty() ? "block.mintmachine_economy.market_stall.tooltip"
                : "block.mintmachine_economy.job_site.tooltip." + profession;
        tooltip.add(Component.translatable(key).withStyle(ChatFormatting.GRAY));
    }
}
