package dev.fantasyfeudalism.questboard.mixin;

import dev.fantasyfeudalism.questboard.QuestActivityHooks;
import dev.fantasyfeudalism.questboard.QuestDefinition;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BeehiveBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BeehiveBlock.class)
public abstract class BeehiveQuestMixin {
    @Inject(method = "useItemOn", at = @At("RETURN"))
    private void ffb$harvest(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player,
            InteractionHand hand, BlockHitResult hit, CallbackInfoReturnable<ItemInteractionResult> cir) {
        if (level instanceof ServerLevel serverLevel && player instanceof ServerPlayer serverPlayer
                && state.getValue(BeehiveBlock.HONEY_LEVEL) == 5
                && level.getBlockState(pos).hasProperty(BeehiveBlock.HONEY_LEVEL)
                && level.getBlockState(pos).getValue(BeehiveBlock.HONEY_LEVEL) == 0)
            QuestActivityHooks.credit(serverPlayer, QuestDefinition.Kind.HONEY, "minecraft:honeycomb", serverLevel, pos, 1, null);
    }
}
