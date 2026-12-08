package dev.fantasyfeudalism.questboard.mixin;

import dev.fantasyfeudalism.questboard.QuestActivityHooks;
import dev.fantasyfeudalism.questboard.QuestDefinition;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ThrownPotion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ThrownPotion.class)
public abstract class PotionHealingQuestMixin {
    @Unique private final Map<ServerPlayer, Float> ffb$healthBefore = new HashMap<>();

    @Inject(method = "applySplash", at = @At("HEAD"))
    private void ffb$before(Iterable<MobEffectInstance> effects, Entity directHit, CallbackInfo ci) {
        var potion = (ThrownPotion)(Object)this;
        ffb$healthBefore.clear();
        if (!(potion.getOwner() instanceof ServerPlayer owner)) return;
        for (var target : potion.level().getEntitiesOfClass(ServerPlayer.class, potion.getBoundingBox().inflate(4,2,4)))
            if (target != owner && target.isAlive() && !target.isCreative() && !target.isSpectator())
                ffb$healthBefore.put(target, target.getHealth());
    }

    @Inject(method = "applySplash", at = @At("RETURN"))
    private void ffb$after(Iterable<MobEffectInstance> effects, Entity directHit, CallbackInfo ci) {
        var potion = (ThrownPotion)(Object)this;
        if (potion.getOwner() instanceof ServerPlayer owner)
            for (var entry : ffb$healthBefore.entrySet())
                if (entry.getKey().getHealth() > entry.getValue())
                    QuestActivityHooks.credit(owner, QuestDefinition.Kind.HEAL, "minecraft:player", owner.serverLevel(),
                            entry.getKey().blockPosition(), 1, potion.getUUID() + ":" + entry.getKey().getUUID());
        ffb$healthBefore.clear();
    }
}
