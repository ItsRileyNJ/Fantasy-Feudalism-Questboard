package dev.fantasyfeudalism.questboard.mixin;

import dev.fantasyfeudalism.questboard.QuestActivityHooks;
import dev.fantasyfeudalism.questboard.QuestDefinition;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayerGameMode.class)
public abstract class MiningQuestMixin {
    @Shadow @Final protected ServerPlayer player;
    @org.spongepowered.asm.mixin.Unique private boolean ffb$silkTouch;

    @Inject(method = "destroyBlock", at = @At("HEAD"))
    private void ffb$tool(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        var registry = player.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT);
        ffb$silkTouch = registry.getHolder(net.minecraft.world.item.enchantment.Enchantments.SILK_TOUCH)
                .map(enchantment -> net.minecraft.world.item.enchantment.EnchantmentHelper.getItemEnchantmentLevel(
                        enchantment, player.getMainHandItem()) > 0).orElse(false);
    }

    @Inject(method = "removeBlock", at = @At("RETURN"))
    private void ffb$removed(BlockPos pos, BlockState state, boolean canHarvest, CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValue() || !canHarvest) return;
        QuestActivityHooks.broken(player, pos, state, ffb$silkTouch);
    }
}
