package dev.fantasyfeudalism.questboard.mixin;

import dev.fantasyfeudalism.questboard.QuestActivityHooks;
import dev.fantasyfeudalism.questboard.QuestDefinition;

import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawner;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerData;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(TrialSpawner.class)
public abstract class TrialSpawnerQuestMixin {
    @Inject(method = "tickServer", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/block/entity/trialspawner/TrialSpawner;setState(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/entity/trialspawner/TrialSpawnerState;)V", shift = At.Shift.AFTER))
    private void ffb$completed(ServerLevel level, BlockPos pos, boolean ominous, CallbackInfo ci) {
        var spawner = (TrialSpawner)(Object)this;
        if (spawner.getState() != TrialSpawnerState.WAITING_FOR_REWARD_EJECTION) return;
        var receipt = level.dimension().location() + ":" + pos.asLong() + ":" + level.getGameTime();
        for (UUID id : ((TrialSpawnerDataQuestAccessor)(Object)spawner.getData()).ffb$detectedPlayers()) {
            var player = level.getServer().getPlayerList().getPlayer(id);
            if (player != null && player.level() == level && player.distanceToSqr(pos.getX()+0.5, pos.getY()+0.5, pos.getZ()+0.5) <= 48*48)
                QuestActivityHooks.credit(player, QuestDefinition.Kind.TRIAL, "minecraft:trial_spawner", level, pos, 1, receipt);
        }
    }
}
