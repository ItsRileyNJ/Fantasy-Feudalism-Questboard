package dev.fantasyfeudalism.questboard.mixin;

import dev.fantasyfeudalism.questboard.QuestActivityHooks;
import dev.fantasyfeudalism.questboard.QuestDefinition;

import java.util.Set;
import java.util.UUID;
import net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TrialSpawnerData.class)
public interface TrialSpawnerDataQuestAccessor {
    @Accessor("detectedPlayers")
    Set<UUID> ffb$detectedPlayers();
}
