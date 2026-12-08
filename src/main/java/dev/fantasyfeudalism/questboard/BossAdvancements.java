package dev.fantasyfeudalism.questboard;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import net.minecraft.world.entity.EntityType;
import java.util.UUID;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.storage.LevelResource;

/** Real advancement progress is the authority, including for offline party participants. */
final class BossAdvancements {
    private static final double ENCOUNTER_DISTANCE = 48;
    private final MinecraftServer server;
    private final Map<UUID, SavedProgress> offline = new HashMap<>();
    private final List<EntityType<?>> bossTypes = BuiltInRegistries.ENTITY_TYPE.stream()
            .filter(type -> BossAdvancementGate.encounterAdvancement(BuiltInRegistries.ENTITY_TYPE.getKey(type).toString()) != null)
            .toList();
    private record SavedProgress(long modified, long size, JsonObject data) {}

    BossAdvancements(MinecraftServer server) { this.server = server; }

    boolean has(UUID id, String advancement) {
        var holder = server.getAdvancements().get(ResourceLocation.parse(advancement));
        if (holder == null) return false;
        var player = server.getPlayerList().getPlayer(id);
        if (player != null) {
            offline.remove(id);
            return player.getAdvancements().getOrStartProgress(holder).isDone();
        }
        // Offline files may predate a datapack update; evaluate their earned criteria against the current requirements.
        var data = savedProgress(id);
        if (data == null || !data.has(advancement) || !data.get(advancement).isJsonObject()) return false;
        var progress = data.getAsJsonObject(advancement);
        var criteria = progress.get("criteria");
        return criteria != null && criteria.isJsonObject() && holder.value().requirements().test(name -> {
            var earned = criteria.getAsJsonObject().get(name);
            return earned != null && earned.isJsonPrimitive() && earned.getAsJsonPrimitive().isString();
        });
    }

    private JsonObject savedProgress(UUID id) {
        var path = server.getWorldPath(LevelResource.PLAYER_ADVANCEMENTS_DIR).resolve(id + ".json");
        try {
            if (!Files.isRegularFile(path)) return null;
            long modified = Files.getLastModifiedTime(path).toMillis(), size = Files.size(path);
            var cached = offline.get(id);
            if (cached != null && cached.modified == modified && cached.size == size) return cached.data;
            try (var reader = Files.newBufferedReader(path)) {
                var json = JsonParser.parseReader(reader);
                if (!json.isJsonObject()) return null;
                var result = json.getAsJsonObject();
                offline.put(id, new SavedProgress(modified, size, result));
                return result;
            }
        } catch (IOException | RuntimeException exception) {
            return null; // Unreadable or missing progress must never unlock a quest.
        }
    }

    private static boolean validPlayer(ServerPlayer player) {
        return player.isAlive() && !player.isCreative() && !player.isSpectator();
    }

    private boolean unlocked(ServerPlayer player, String advancement) {
        AdvancementHolder holder = server.getAdvancements().get(ResourceLocation.parse(advancement));
        return holder != null && player.getAdvancements().getOrStartProgress(holder).isDone();
    }

    private void unlock(ServerPlayer player, String advancement) {
        var holder = server.getAdvancements().get(ResourceLocation.parse(advancement));
        if (holder != null && !player.getAdvancements().getOrStartProgress(holder).isDone())
            player.getAdvancements().award(holder, "encountered");
    }

    void encounter(ServerPlayer player, LivingEntity entity) {
        if (player.isCreative() || player.isSpectator()) return;
        var id = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
        var advancement = BossAdvancementGate.encounterAdvancement(id);
        if (advancement != null) unlock(player, advancement);
    }

    void scan(ServerPlayer player) {
        if (!validPlayer(player)) return;
        // Prior kills also demonstrate an encounter, including players who fought bosses before installing this version.
        boolean missing = false;
        for (var type : bossTypes) {
            String target = BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
            String advancement = BossAdvancementGate.encounterAdvancement(target);
            if (advancement == null || unlocked(player, advancement)) continue;
            if (player.getStats().getValue(Stats.ENTITY_KILLED, type) > 0) unlock(player, advancement);
            else missing = true;
        }
        if (!missing) return;
        for (var entity : player.serverLevel().getEntitiesOfClass(LivingEntity.class,
                player.getBoundingBox().inflate(ENCOUNTER_DISTANCE),
                e -> e.isAlive() && BossAdvancementGate.encounterAdvancement(BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString()) != null)) {
            if (player.distanceToSqr(entity) <= ENCOUNTER_DISTANCE * ENCOUNTER_DISTANCE && player.hasLineOfSight(entity))
                encounter(player, entity);
        }
    }
}
