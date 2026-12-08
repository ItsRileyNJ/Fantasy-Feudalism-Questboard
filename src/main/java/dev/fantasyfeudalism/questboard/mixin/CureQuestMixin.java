package dev.fantasyfeudalism.questboard.mixin;

import dev.fantasyfeudalism.questboard.QuestActivityHooks;
import dev.fantasyfeudalism.questboard.QuestDefinition;

import net.minecraft.advancements.critereon.CuredZombieVillagerTrigger;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.npc.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CuredZombieVillagerTrigger.class)
public abstract class CureQuestMixin {
    @Inject(method = "trigger", at = @At("HEAD"))
    private void ffb$cured(ServerPlayer player, Zombie zombie, Villager villager, CallbackInfo ci) {
        QuestActivityHooks.credit(player, QuestDefinition.Kind.CURE, "minecraft:zombie_villager",
                player.serverLevel(), villager.blockPosition(), 1, villager.getUUID().toString());
    }
}
