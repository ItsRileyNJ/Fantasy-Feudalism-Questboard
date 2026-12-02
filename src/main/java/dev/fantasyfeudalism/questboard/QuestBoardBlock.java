package dev.fantasyfeudalism.questboard;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

final class QuestBoardBlock extends HorizontalDirectionalBlock {
    static final MapCodec<QuestBoardBlock> CODEC = simpleCodec(QuestBoardBlock::new);
    static final IntegerProperty PART = IntegerProperty.create("part", 0, 5);
    static final int ANCHOR = 1;

    QuestBoardBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.SOUTH).setValue(PART, ANCHOR));
    }

    @Override
    protected MapCodec<QuestBoardBlock> codec() { return CODEC; }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, PART);
    }

    static BlockPos part(BlockPos anchor, Direction facing, int part) {
        return anchor.relative(facing.getCounterClockWise(), part % 3 - 1).above(part / 3);
    }

    static BlockPos anchor(BlockPos part, BlockState state) {
        int index = state.getValue(PART);
        return part.relative(state.getValue(FACING).getCounterClockWise(), 1 - index % 3).below(index / 3);
    }

    static boolean isAnchor(BlockState state) {
        return state.getBlock() instanceof QuestBoardBlock && state.getValue(PART) == ANCHOR;
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        var placer = context.getPlayer();
        if (placer == null || !context.getLevel().isClientSide && !placer.hasPermissions(2)) return null;
        var facing = context.getHorizontalDirection().getOpposite();
        var anchor = context.getClickedPos();
        var level = context.getLevel();
        for (int i = 0; i < 6; i++) {
            var part = part(anchor, facing, i);
            if (level.isOutsideBuildHeight(part) || !level.getWorldBorder().isWithinBounds(part)
                    || !level.hasChunkAt(part) || !level.getBlockState(part).canBeReplaced()
                    || !level.mayInteract(placer, part)
                    || !level.isUnobstructed(defaultBlockState().setValue(FACING, facing).setValue(PART, i),
                            part, CollisionContext.of(placer))) return null;
        }
        for (int i : new int[] {0, 2}) {
            var floor = part(anchor, facing, i).below();
            if (!level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)) return null;
        }
        return defaultBlockState().setValue(FACING, facing);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        if (!(level instanceof ServerLevel world)) return;
        for (int i = 0; i < 6; i++) {
            if (i != ANCHOR) {
                level.setBlock(part(pos, state.getValue(FACING), i), state.setValue(PART, i), Block.UPDATE_ALL);
            }
        }
        var runtime = QuestBoardMod.runtime(world.getServer());
        if (runtime != null) runtime.ledger.addBoard(QuestRuntime.location(world, pos));
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement, boolean moved) {
        super.onRemove(state, level, pos, replacement, moved);
        if (!(level instanceof ServerLevel world) || replacement.is(this)) return;
        var anchor = anchor(pos, state);
        var facing = state.getValue(FACING);
        if (!pos.equals(anchor)) {
            var root = world.getBlockState(anchor);
            if (isAnchor(root) && root.getValue(FACING) == facing) world.removeBlock(anchor, false);
            return;
        }
        for (int i = 0; i < 6; i++) {
            if (i == ANCHOR) continue;
            var other = part(anchor, facing, i);
            var otherState = world.getBlockState(other);
            if (otherState.is(this) && otherState.getValue(FACING) == facing && otherState.getValue(PART) == i)
                world.removeBlock(other, false);
        }
        var runtime = QuestBoardMod.runtime(world.getServer());
        if (runtime != null) runtime.removeBoard(world, anchor);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (level.isClientSide) return InteractionResult.SUCCESS;
        if (!(player instanceof ServerPlayer serverPlayer) || player.isSpectator()) return InteractionResult.PASS;
        var world = serverPlayer.serverLevel();
        var anchor = anchor(pos, state);
        var runtime = QuestBoardMod.runtime(world.getServer());
        if (runtime == null) {
            QuestRuntime.message(serverPlayer, "The Quest Board data is unavailable. Contact an administrator.");
            return InteractionResult.CONSUME;
        }
        if (isAnchor(level.getBlockState(anchor))) runtime.act(serverPlayer, () -> {
            runtime.ledger.addBoard(QuestRuntime.location(world, anchor));
            QuestMenu.open(serverPlayer, runtime, anchor, false);
        });
        return InteractionResult.CONSUME;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return shape(state, true);
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return shape(state, false);
    }

    private static VoxelShape shape(BlockState state, boolean outline) {
        int part = state.getValue(PART);
        int column = part % 3;
        double x1 = column == 0 ? 1.5 : 0, x2 = column == 2 ? 14.5 : 16;
        double y1 = part == ANCHOR ? 4 : 0;
        double y2 = part >= 3 ? column == 1 ? 5.5 : 11 : 16;
        var facing = state.getValue(FACING);
        if (outline) return rotated(facing, x1, y1, 5.5, x2, y2, 10.5);
        var panel = rotated(facing, Math.max(x1, column == 0 ? 6 : 0), part < 3 ? 6 : 0, 7,
                Math.min(x2, column == 2 ? 10 : 16), part < 3 ? 16 : 5.5, 9);
        if (column == 1) return panel;
        var post = rotated(facing, column == 0 ? 2 : 10, 0, 6, column == 0 ? 6 : 14,
                part < 3 ? 16 : 6, 10);
        if (part < 3) return Shapes.or(panel, post);
        var cap = rotated(facing, column == 0 ? 1.5 : 9.5, 6, 5.5, column == 0 ? 6.5 : 14.5, 11, 10.5);
        return Shapes.or(panel, post, cap);
    }

    private static VoxelShape rotated(Direction direction, double x1, double y1, double z1,
            double x2, double y2, double z2) {
        return switch (direction) {
            case WEST -> box(16 - z2, y1, x1, 16 - z1, y2, x2);
            case NORTH -> box(16 - x2, y1, 16 - z2, 16 - x1, y2, 16 - z1);
            case EAST -> box(z1, y1, 16 - x2, z2, y2, 16 - x1);
            default -> box(x1, y1, z1, x2, y2, z2);
        };
    }
}
