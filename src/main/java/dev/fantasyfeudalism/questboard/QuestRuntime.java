package dev.fantasyfeudalism.questboard;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import static dev.fantasyfeudalism.questboard.QuestDefinition.*;
import static dev.fantasyfeudalism.questboard.QuestState.*;

final class QuestRuntime implements QuestLedger.Eligibility {
    private static final int MIN_CONTRACT_SECONDS = 60;
    private static final int MAX_CONTRACT_SECONDS = 604800;
    private static final int MAX_CONTRACT_ITEMS = 2304;

    final MinecraftServer server;
    final QuestLedger ledger;
    final CompanionMods companions;
    private final BossAdvancements bossAdvancements;
    private final Path config = FMLPaths.CONFIGDIR.get().resolve("ffb/quest-board.json");
    private boolean loggedTickError;

    QuestRuntime(MinecraftServer server) throws IOException {
        this.server = server;
        bossAdvancements = new BossAdvancements(server);
        companions = new CompanionMods(server);
        var catalog = withModdedTargets(QuestCatalog.read(config, companions.currencyAvailable()));
        validate(catalog);
        ledger = new QuestLedger(server.getWorldPath(LevelResource.ROOT).resolve("ffb/quests.json"),
                catalog, companions, this);
    }

    void reload() throws IOException {
        var catalog = withModdedTargets(QuestCatalog.read(config, companions.currencyAvailable()));
        validate(catalog);
        ledger.catalog = catalog;
        ledger.tick(now());
    }

    private QuestCatalog withModdedTargets(QuestCatalog catalog) {
        var leviathans = BuiltInRegistries.ENTITY_TYPE.keySet().stream()
                .filter(key -> !key.getNamespace().equals("minecraft") && key.getPath().equals("leviathan"))
                .map(ResourceLocation::toString).toList();
        if (leviathans.isEmpty()) return catalog;
        var templates = catalog.templates().stream().map(quest -> {
            if (!quest.id().equals("legendary_hunt") || quest.objectives().size() != 1) return quest;
            var old = quest.objectives().getFirst();
            if (!old.target().equals("minecraft:ender_dragon") || !old.variants().isEmpty()) return quest;
            var choices = new ArrayList<>(leviathans);
            choices.add(old.target());
            var objective = new Objective(old.kind(), old.target(), old.amount(), old.name(), old.area(), old.entity(),
                    old.clue(), old.dimension(), old.structure(), old.enchantment(), old.enchantmentLevel(), old.potion(),
                    old.condition(), old.unique(), old.maxAmount(), choices);
            return new QuestDefinition(quest.id(), quest.title(), quest.description(), List.of(objective), quest.reward(),
                    quest.rules(), quest.prerequisites(), quest.sequential(), quest.requiredAdvancements());
        }).toList();
        return new QuestCatalog(catalog.settlements(), catalog.boards(), catalog.quests(), templates);
    }

    private void validate(QuestCatalog catalog) {
        for (var definitions : List.of(catalog.quests(), catalog.templates())) {
            for (var quest : definitions) {
                for (var objective : quest.objectives()) {
                    if (objective.area() != null && level(objective.area().dimension()) == null)
                        throw new IllegalArgumentException(quest.id() + ": unknown dimension " + objective.area().dimension());
                    if (objective.dimension() != null && level(objective.dimension()) == null)
                        throw new IllegalArgumentException(quest.id() + ": unknown objective dimension " + objective.dimension());
                    if (objective.structure() != null && !server.registryAccess().registryOrThrow(Registries.STRUCTURE)
                            .containsKey(ResourceLocation.parse(objective.structure())))
                        throw new IllegalArgumentException(quest.id() + ": unknown structure " + objective.structure());
                    if (objective.enchantment() != null && !server.registryAccess().registryOrThrow(Registries.ENCHANTMENT)
                            .containsKey(ResourceLocation.parse(objective.enchantment())))
                        throw new IllegalArgumentException(quest.id() + ": unknown enchantment " + objective.enchantment());
                    if (objective.potion() != null && !BuiltInRegistries.POTION.containsKey(ResourceLocation.parse(objective.potion())))
                        throw new IllegalArgumentException(quest.id() + ": unknown potion " + objective.potion());
                    if (objective.kind() == Kind.EXPLORATION || objective.kind() == Kind.ESCORT || Objective.parcelKind(objective.kind())) continue;
                    var targets = new ArrayList<>(objective.variants());
                    targets.add(objective.target());
                    for (String target : targets) {
                        var key = ResourceLocation.parse(target);
                        boolean exists = switch (objective.kind()) {
                            case MINE, HARVEST, TRIAL, VAULT -> BuiltInRegistries.BLOCK.containsKey(key);
                            case HONEY, FISH, BREW, GATHERING, DELIVERY, LOOT_DROP -> BuiltInRegistries.ITEM.containsKey(key);
                            default -> BuiltInRegistries.ENTITY_TYPE.containsKey(key);
                        };
                        if (!exists || target.equals("minecraft:air"))
                            throw new IllegalArgumentException(quest.id() + ": unknown objective target " + target);
                    }
                }
                for (var item : quest.reward().items()) {
                    if (item.item().equals("minecraft:air") || !BuiltInRegistries.ITEM.containsKey(ResourceLocation.parse(item.item())))
                        throw new IllegalArgumentException(quest.id() + ": unknown reward item " + item.item());
                }
            }
        }
    }

    static long now() { return System.currentTimeMillis(); }

    static String location(ServerLevel level, BlockPos pos) {
        return level.dimension().location() + "|" + pos.asLong();
    }

    static String dimension(Level level) { return level.dimension().location().toString(); }

    ServerLevel level(String key) {
        return server.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(key)));
    }

    record BoardLocation(String dimension, BlockPos position) {
        static BoardLocation parse(String board) {
            int divider = board.indexOf('|');
            return new BoardLocation(board.substring(0, divider), BlockPos.of(Long.parseLong(board.substring(divider + 1))));
        }

        boolean inside(Area area) {
            var center = net.minecraft.world.phys.Vec3.atCenterOf(position);
            return area.contains(dimension, center.x, center.y, center.z);
        }
    }

    private CompanionMods.Settlement settlement(String board) {
        if (!ledger.catalog.settlements()) return null;
        var location = BoardLocation.parse(board);
        return companions.settlement(level(location.dimension()), location.position());
    }

    @Override
    public int reputation(UUID player, String board) { return ledger.state.reputation.getOrDefault(player, 0); }

    @Override
    public int rank(String board) {
        var settlement = settlement(board);
        return settlement == null ? 0 : settlement.rank();
    }

    @Override
    public boolean hasAdvancement(UUID player, String advancement) {
        return bossAdvancements.has(player, advancement);
    }

    @Override
    public boolean availableQuest(String board, QuestDefinition quest) {
        for (var objective : quest.objectives()) {
            if (objective.kind() == Kind.HEAL && !server.isDedicatedServer() && !server.isPublished()) return false;
            if (objective.kind() == Kind.ESCORT && new UUID(0, 0).equals(objective.entity())) return false;
            if (Objective.parcelKind(objective.kind())) {
                if (objective.area() == null) {
                    if (server.isDedicatedServer() || !BoardLocation.parse(board).dimension().equals("minecraft:overworld")) return false;
                } else if (ledger.state.boards.keySet().stream().noneMatch(key -> !key.equals(board)
                        && BoardLocation.parse(key).inside(objective.area()))) return false;
            }
        }
        return true;
    }

    Run accept(ServerPlayer player, String board, String offer, boolean party) {
        var run = ledger.accept(board, offer, player.getUUID(), party, now());
        issueParcel(player, run);
        return run;
    }

    private void issueParcel(ServerPlayer player, Run run) {
        if (run.quest.objectives().stream().noneMatch(o -> Objective.parcelKind(o.kind())) || run.parcelOwner != null) return;
        var origin = BoardLocation.parse(run.board);
        var world = level(origin.dimension());
        run.originVillage = village(world, origin.position());
        run.parcelOwner = player.getUUID();
        var parcel = new ItemStack(QuestBoardMod.SEALED_PARCEL.get());
        parcel.set(DataComponents.CUSTOM_NAME, Component.literal("Sealed Quest Parcel"));
        parcel.set(DataComponents.MAX_STACK_SIZE, 1);
        var data = new CompoundTag();
        data.putUUID("ffb_quest_parcel", run.id);
        parcel.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        var reward = new Reward(List.of(new ItemAmount("ffb:sealed_parcel", 1, QuestInventory.encode(player, parcel))), 0, 0, List.of());
        run.parcelReward = ledger.parcel(player.getUUID(), reward);
        ledger.save();
        var credit = QuestInventory.give(player, reward.items());
        if (!credit.slots().isEmpty()) {
            begin(player, new Transfer(UUID.randomUUID(), player.getUUID(), TransferKind.PARCEL, credit.slots(), null, 0,
                    List.of(), null, run.parcelReward, new Reward(credit.remaining(), 0, 0, List.of()), 0));
            message(player, "You received a sealed parcel. Carry it to the destination.");
        } else message(player, "Your sealed parcel is ready in the rewards inbox. Make room and claim it before traveling.");
    }

    private static UUID parcelRun(ItemStack stack) {
        var data = stack.get(DataComponents.CUSTOM_DATA);
        if (!stack.is(QuestBoardMod.SEALED_PARCEL.get()) || data == null) return null;
        var tag = data.copyTag();
        return tag.hasUUID("ffb_quest_parcel") ? tag.getUUID("ffb_quest_parcel") : null;
    }

    private static String village(ServerLevel level, BlockPos pos) {
        if (level == null || !level.dimension().equals(Level.OVERWORLD)) return null;
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        for (var entry : registry.getTag(StructureTags.VILLAGE).stream().flatMap(set -> set.stream()).toList()) {
            var start = level.structureManager().getStructureAt(pos, entry.value());
            if (start.isValid()) return level.dimension().location() + ":" + start.getChunkPos().toLong();
        }
        return null;
    }

    private boolean qualifies(Objective objective, ServerLevel world, BlockPos pos) {
        if (objective.dimension() != null && !objective.dimension().equals(dimension(world))) return false;
        if (objective.area() != null && !objective.area().contains(dimension(world), pos.getX()+0.5, pos.getY()+0.5, pos.getZ()+0.5)) return false;
        if (objective.structure() == null) return true;
        var structure = world.registryAccess().registryOrThrow(Registries.STRUCTURE).get(ResourceLocation.parse(objective.structure()));
        return structure != null && world.structureManager().getStructureAt(pos, structure).isValid();
    }

    private static boolean survival(ServerPlayer p) { return p.isAlive() && !p.isCreative() && !p.isSpectator(); }

    private boolean killCondition(Objective objective, LivingEntity victim) {
        if (objective.condition().equals("enhanced"))
            return !victim.getActiveEffects().isEmpty() || java.util.stream.Stream.of(EquipmentSlot.values())
                    .anyMatch(slot -> victim.getItemBySlot(slot).isEnchanted());
        if (objective.condition().equals("armored"))
            return java.util.stream.Stream.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)
                    .allMatch(slot -> !victim.getItemBySlot(slot).isEmpty());
        return true;
    }

    private boolean itemMatches(ServerPlayer player, Objective objective, ItemStack stack) {
        if (stack.is(QuestBoardMod.SEALED_PARCEL.get())) return false;
        if (!BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(objective.target())) return false;
        if (objective.enchantment() != null) {
            var enchantment = player.registryAccess().registryOrThrow(Registries.ENCHANTMENT)
                    .getHolder(ResourceLocation.parse(objective.enchantment()));
            if (enchantment.isEmpty() || EnchantmentHelper.getItemEnchantmentLevel(enchantment.get(), stack) < objective.enchantmentLevel()) return false;
        }
        if (objective.potion() != null) {
            var contents = stack.get(DataComponents.POTION_CONTENTS);
            if (contents == null || contents.potion().isEmpty() || contents.potion().get().unwrapKey().isEmpty()
                    || !contents.potion().get().unwrapKey().get().location().toString().equals(objective.potion())) return false;
        }
        return true;
    }

    // Event credit is evaluated on the logical server and shared only with the original quest roster.
    void eventProgress(ServerPlayer player, Kind kind, String target, ServerLevel world, BlockPos pos, int amount, String receipt) {
        if (!survival(player) || amount <= 0 || ledger.active(player.getUUID()).isEmpty()) return;
        act(player, () -> {
            ledger.tick(now());
            boolean changed = false;
            for (var run : ledger.active(player.getUUID())) {
                if (!nearbySupport(run, player, player)) continue;
                for (int i : openObjectives(run)) {
                    var objective = run.quest.objectives().get(i);
                    if (objective.kind() != kind || !objective.target().equals(target) || !qualifies(objective, world, pos)) continue;
                    if (receipt != null && !run.credited.computeIfAbsent(i, ignored -> new HashSet<>()).add(receipt)) continue;
                    changed |= ledger.progress(run, i, player.getUUID(), amount);
                }
            }
            if (changed) ledger.save();
        });
    }

    void brewed(ServerPlayer player, ItemStack stack) {
        if (!survival(player) || ledger.active(player.getUUID()).isEmpty()) return;
        act(player, () -> {
            ledger.tick(now());
            boolean changed = false;
            for (var run : ledger.active(player.getUUID())) {
                if (!nearbySupport(run, player, player)) continue;
                for (int i : openObjectives(run)) {
                    var objective = run.quest.objectives().get(i);
                    if (objective.kind() == Kind.BREW && itemMatches(player, objective, stack)
                            && qualifies(objective, player.serverLevel(), player.blockPosition()))
                        changed |= ledger.progress(run, i, player.getUUID(), stack.getCount());
                }
            }
            if (changed) ledger.save();
        });
    }

    void blockBroken(ServerPlayer player, BlockPos pos, BlockState state, boolean silkTouch) {
        var world = player.serverLevel();
        String block = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        if (!silkTouch) eventProgress(player, Kind.MINE, block, world, pos, 1, null);
        if (state.getBlock() instanceof CropBlock crop && crop.isMaxAge(state))
            eventProgress(player, Kind.HARVEST, block, world, pos, 1, null);
    }

    void died(ServerPlayer player) {
        act(player, () -> {
            if (ledger.failRuns(run -> ledger.participating(run, player.getUUID())
                    && java.util.stream.IntStream.range(0, run.targets.length).anyMatch(i ->
                            run.quest.objectives().get(i).kind() == Kind.SMUGGLE && run.progress[i] < run.targets[i]))) ledger.save();
        });
    }

    void act(ServerPlayer player, Runnable action) {
        act(player, action, ignored -> {});
    }

    void act(ServerPlayer player, Runnable action, java.util.function.Consumer<String> feedback) {
        try {
            action.run();
        } catch (IllegalArgumentException ex) {
            report(player, feedback, ex.getMessage());
        } catch (RuntimeException ex) {
            QuestBoardMod.LOGGER.error("Quest Board action failed for {}", player.getUUID(), ex);
            report(player, feedback, ex instanceof IllegalStateException && ex.getMessage() != null
                    ? ex.getMessage() : "The quest action failed. Contact an administrator.");
        }
    }

    private static void report(ServerPlayer player, java.util.function.Consumer<String> feedback, String message) {
        message(player, message);
        feedback.accept(message);
    }

    static void message(ServerPlayer player, String message) { player.sendSystemMessage(Component.literal(message)); }

    void tick() {
        if (server.getTickCount() % 10 != 0) return;
        try {
            ledger.tick(now());
            boolean changed = false;
            Set<UUID> escorts = new HashSet<>();
            for (var run : List.copyOf(ledger.state.runs.values())) changed |= worldProgress(run, escorts);
            if (changed) ledger.save();
            for (var player : server.getPlayerList().getPlayers()) {
                if (Math.floorMod(server.getTickCount() / 10 + player.getUUID().hashCode(), 4) == 0) bossAdvancements.scan(player);
                if (ledger.state.failures.containsKey(player.getUUID())) notifyFailures(player);
            }
            loggedTickError = false;
        } catch (RuntimeException exception) {
            if (!loggedTickError) QuestBoardMod.LOGGER.error("Quest Board update failed.", exception);
            loggedTickError = true;
        }
    }

    void login(ServerPlayer player) {
        act(player, () -> {
            bossAdvancements.scan(player);
            ledger.tick(now());
            notifyFailures(player);
            recover(player);
            for (var run : ledger.active(player.getUUID())) issueParcel(player, run);
            if (hasRewards(player.getUUID()))
                message(player, "Quest rewards are ready. Open a board or use /questboard claim.");
        });
    }

    void removeBoard(ServerLevel level, BlockPos anchor) {
        ledger.removeBoard(location(level, anchor));
    }

    private void notifyFailures(ServerPlayer player) {
        int failures = ledger.state.failures.getOrDefault(player.getUUID(), 0);
        if (failures == 0) return;
        ledger.writable();
        for (int i = 0; i < failures; i++) message(player, QuestLedger.FAILURE_MESSAGE);
        ledger.state.failures.remove(player.getUUID());
        ledger.save();
    }

    private boolean inArea(Area area, net.minecraft.world.entity.Entity entity) {
        return area == null || area.contains(dimension(entity.level()), entity.getX(), entity.getY(), entity.getZ());
    }

    private boolean nearbySupport(Run run, ServerPlayer player, net.minecraft.world.entity.Entity reference) {
        int radius = run.quest.rules().radius();
        if (run.party == null || radius == 0) return true;
        double maxDistance = radius * radius;
        if (player.level() != reference.level() || player.distanceToSqr(reference) > maxDistance) return false;
        for (UUID id : run.members.keySet()) {
            if (id.equals(player.getUUID()) || !ledger.participating(run, id)) continue;
            var teammate = server.getPlayerList().getPlayer(id);
            if (teammate != null && teammate.isAlive() && !teammate.isSpectator() && teammate.level() == reference.level()
                    && teammate.distanceToSqr(reference) <= maxDistance) return true;
        }
        return false;
    }

    void bossCombat(net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post event) {
        if (event.getNewDamage() <= 0 && event.getBlockedDamage() <= 0) return;
        if (event.getEntity() instanceof ServerPlayer player && event.getSource().getEntity() instanceof LivingEntity attacker)
            bossAdvancements.encounter(player, attacker);
        else if (event.getSource().getEntity() instanceof ServerPlayer player)
            bossAdvancements.encounter(player, event.getEntity());
    }

    void killed(LivingDeathEvent event) {
        if (event.getEntity() instanceof ServerPlayer dead) died(dead);
        if (!(event.getSource().getEntity() instanceof ServerPlayer player) || !survival(player)) return;
        var victim = event.getEntity();
        String target = BuiltInRegistries.ENTITY_TYPE.getKey(victim.getType()).toString();
        String name = victim.hasCustomName() ? victim.getCustomName().getString() : "";
        act(player, () -> {
            bossAdvancements.encounter(player, victim);
            var active = ledger.active(player.getUUID());
            if (active.isEmpty()) return;
            ledger.tick(now());
            boolean changed = false;
            for (var run : active) {
                if (!ledger.state.runs.containsKey(run.id) || !nearbySupport(run, player, victim)) continue;
                var indexes = openObjectives(run);
                for (int i : indexes) {
                    var objective = run.quest.objectives().get(i);
                    if (objective.kind() == Kind.DEFEND
                            && (victim instanceof Raider raider ? raider.getCurrentRaid() == null : !(victim instanceof Enemy)))
                        continue;
                    if (objective.matchesKill(target, name, victim.getUUID()) && victim.level() instanceof ServerLevel world && qualifies(objective, world, victim.blockPosition()) && killCondition(objective, victim))
                        changed |= ledger.progress(run, i, player.getUUID(), 1);
                }
            }
            if (changed) ledger.save();
        });
    }

    private List<Integer> openObjectives(Run run) {
        var open = new ArrayList<Integer>();
        for (int i = 0; i < run.targets.length; i++) if (run.open(i)) open.add(i);
        return open;
    }

    private boolean worldProgress(Run run, Set<UUID> escorts) {
        boolean changed = false;
        for (int i : openObjectives(run)) {
            var objective = run.quest.objectives().get(i);
            var kind = objective.kind();
            if (Objective.parcelKind(kind) && objective.area() == null && !server.isDedicatedServer()) {
                for (UUID member : run.members.keySet()) {
                    var player = server.getPlayerList().getPlayer(member);
                    if (player == null || !survival(player) || !ledger.participating(run, member) || !nearbySupport(run, player, player)) continue;
                    if (QuestInventory.take(player, stack -> run.id.equals(parcelRun(stack)), 1).slots().isEmpty()) continue;
                    String destination = village(player.serverLevel(), player.blockPosition());
                    if (destination == null || destination.equals(run.originVillage)) continue;
                    deliverParcel(player, run, i);
                    run.parcelVillage = destination;
                    changed = true;
                    message(player, "Parcel delivered. Return to the original quest board.");
                    break;
                }
                continue;
            }
            if (kind != Kind.EXPLORATION && kind != Kind.ESCORT && kind != Kind.POPULATION) continue;
            var area = objective.area();
            var world = level(area.dimension());
            if (world == null) continue;
            if (kind == Kind.ESCORT) {
                if (!(world.getEntity(objective.entity()) instanceof PathfinderMob npc) || !npc.isAlive() || !escorts.add(npc.getUUID()))
                    continue;
                var guide = run.members.keySet().stream().map(server.getPlayerList()::getPlayer)
                        .filter(p -> p != null && p.isAlive() && !p.isSpectator() && !p.isCreative() && p.level() == world)
                        .filter(p -> p.distanceToSqr(npc) <= 144 && ledger.participating(run, p.getUUID()) && nearbySupport(run, p, npc))
                        .min(java.util.Comparator.comparingDouble(npc::distanceToSqr)).orElse(null);
                if (guide == null) continue;
                if (inArea(area, npc) && inArea(area, guide) && run.population[i] == 1) {
                    npc.getNavigation().stop();
                    changed |= ledger.progress(run, i, guide.getUUID(), 1);
                } else if (!inArea(area, npc) && guide.distanceToSqr(npc) > 4) {
                    if (npc.getNavigation().moveTo(guide, 1.1) && run.population[i] != 1) {
                        run.population[i] = 1;
                        changed = true;
                    }
                }
                continue;
            }
            for (UUID member : run.members.keySet()) {
                var player = server.getPlayerList().getPlayer(member);
                if (player == null || !player.isAlive() || player.isSpectator() || player.isCreative() || !inArea(area, player)
                        || !ledger.participating(run, member) || !nearbySupport(run, player, player)) continue;
                if (kind == Kind.EXPLORATION) {
                    changed |= ledger.progress(run, i, member, 1);
                } else {
                    int population = population(world, area, objective.target());
                    if (population < 0) break;
                    if (run.population[i] < 0) {
                        run.population[i] = population;
                        changed = true;
                    } else {
                        changed |= ledger.progress(run, i, member, population - run.population[i] - run.progress[i]);
                    }
                }
                break;
            }
        }
        return changed;
    }

    private int population(ServerLevel level, Area area, String target) {
        int minX = area.x() - area.radius(), maxX = area.x() + area.radius();
        int minZ = area.z() - area.radius(), maxZ = area.z() + area.radius();
        for (int x = minX >> 4; x <= maxX >> 4; x++) {
            for (int z = minZ >> 4; z <= maxZ >> 4; z++) {
                if (!level.hasChunk(x, z)) return -1;
            }
        }
        return level.getEntitiesOfClass(LivingEntity.class, new AABB(
                minX, area.y() - area.radius(), minZ, maxX + 1, area.y() + area.radius() + 1, maxZ + 1),
                resident -> resident.isAlive() && BuiltInRegistries.ENTITY_TYPE.getKey(resident.getType()).toString().equals(target)
                        && inArea(area, resident)).size();
    }

    void submit(ServerPlayer player, UUID id, int index, String board) {
        ledger.tick(now());
        recover(player);
        var run = ledger.requireRun(id, player.getUUID());
        if (index < 0 || index >= run.targets.length || !run.open(index))
            throw new IllegalArgumentException("That objective is no longer available.");
        var objective = run.quest.objectives().get(index);
        if (Objective.parcelKind(objective.kind())) {
            if (objective.area() == null || run.board.equals(board) || !BoardLocation.parse(board).inside(objective.area()))
                throw new IllegalArgumentException("Deliver the sealed parcel at the destination board.");
            if (!nearbySupport(run, player, player)) throw new IllegalArgumentException("Another participating member must be nearby.");
            deliverParcel(player, run, index);
            return;
        }
        if (!objective.acceptsItems()) throw new IllegalArgumentException("That objective does not accept items.");
        if (objective.kind() == Kind.DELIVERY && (run.board.equals(board) || !BoardLocation.parse(board).inside(objective.area())))
            throw new IllegalArgumentException("Submit these supplies at a quest board in the delivery area.");
        if (objective.kind() == Kind.GATHERING && (run.quest.rules().originalBoard() || run.contract != null)
                && !run.board.equals(board)) throw new IllegalArgumentException("Submit at the original quest board.");
        if (!nearbySupport(run, player, player)) throw new IllegalArgumentException("Another participating member must be nearby.");
        var debit = QuestInventory.take(player, stack -> itemMatches(player, objective, stack), run.targets[index] - run.progress[index]);
        if (debit.slots().isEmpty()) throw new IllegalArgumentException("You do not have the requested supplies.");
        begin(player, new Transfer(UUID.randomUUID(), player.getUUID(), TransferKind.SUBMISSION,
                debit.slots(), run.id, index, debit.items(), null, null, null, 0));
        message(player, "Supplies submitted.");
    }

    private void deliverParcel(ServerPlayer player, Run run, int index) {
        recover(player);
        var debit = QuestInventory.take(player, stack -> run.id.equals(parcelRun(stack)), 1);
        if (debit.slots().isEmpty()) throw new IllegalArgumentException("You must carry this quest's sealed parcel.");
        begin(player, new Transfer(UUID.randomUUID(), player.getUUID(), TransferKind.SUBMISSION,
                debit.slots(), run.id, index, debit.items(), null, null, null, 0));
    }

    void post(ServerPlayer player, String board, String item, int amount, int offered, int seconds, String title) {
        ledger.tick(now());
        recover(player);
        var settlement = settlement(board);
        if (settlement == null || !settlement.owner().equals(player.getUUID()))
            throw new IllegalArgumentException("Only the current settlement owner can post contracts here.");
        QuestDefinition.range(seconds, MIN_CONTRACT_SECONDS, MAX_CONTRACT_SECONDS, "contract duration in seconds");
        QuestDefinition.range(amount, 1, MAX_CONTRACT_ITEMS, "required supplies");
        QuestDefinition.range(offered, 1, MAX_CONTRACT_ITEMS, "reward items");
        if (ledger.state.contracts.values().stream().filter(contract -> contract.board().equals(board)).count()
                >= QuestLedger.CONTRACTS_PER_BOARD) throw new IllegalArgumentException("This board already has too many funded contracts.");
        var target = ResourceLocation.parse(item);
        if (!BuiltInRegistries.ITEM.containsKey(target) || item.equals("minecraft:air") || item.equals("ffb:sealed_parcel"))
            throw new IllegalArgumentException("The supply item could not be found.");
        var held = player.getMainHandItem().copy();
        if (held.isEmpty() || held.is(QuestBoardMod.SEALED_PARCEL.get())) throw new IllegalArgumentException("Hold a valid reward item in your main hand.");
        var debit = QuestInventory.take(player, stack -> ItemStack.isSameItemSameComponents(stack, held), offered);
        if (debit.items().stream().mapToInt(ItemAmount::count).sum() != offered)
            throw new IllegalArgumentException("You do not have enough matching reward items.");
        var payout = new ItemAmount(BuiltInRegistries.ITEM.getKey(held.getItem()).toString(), offered,
                QuestInventory.encode(player, held.copyWithCount(1)));
        UUID id = UUID.randomUUID();
        var definition = new QuestDefinition("contract." + id, title,
                "Supply request from " + player.getGameProfile().getName() + ". The item reward is held by the board.",
                List.of(new Objective(Kind.GATHERING, item, amount, "", null, null, "")),
                new Reward(List.of(payout), 0, 0, List.of()),
                new Rules(true, true, 1, 32, false, 0, 0, false,
                        Availability.PERMANENT, Distribution.SHARED, 0, 0, 0, 0, true, 0, 0),
                List.of(), false);
        if (!ledger.uniqueContract(board, definition))
            throw new IllegalArgumentException("This board already has a quest with the same requirements.");
        var contract = new Contract(id, board, player.getUUID(), now() + seconds * 1000L, definition);
        begin(player, new Transfer(UUID.randomUUID(), player.getUUID(), TransferKind.FUNDING,
                debit.slots(), null, 0, debit.items(), contract, null, null, 0));
        message(player, "Contract posted and funded. Required supplies: " + definition.objectives().getFirst().requiredAmount(1)
                + " per participating player.");
    }

    private void begin(ServerPlayer player, Transfer transfer) {
        ledger.writable();
        if (ledger.state.transfers.containsKey(player.getUUID())) throw new IllegalStateException("An inventory action is still pending.");
        ledger.state.transfers.put(player.getUUID(), transfer);
        ledger.save();
        recover(player);
    }

    void recover(ServerPlayer player) {
        var transfer = ledger.state.transfers.get(player.getUUID());
        if (transfer == null) return;
        ledger.writable();
        try {
            QuestInventory.apply(player, transfer);
        } catch (IOException ex) {
            throw new IllegalStateException("Inventory settlement is pending. Rejoin or contact an administrator.", ex);
        }
        switch (transfer.kind()) {
            case SUBMISSION -> {
                var run = ledger.state.runs.get(transfer.run());
                int count = transfer.deposited().stream().mapToInt(ItemAmount::count).sum();
                int applied = 0;
                if (run != null) {
                    int index = transfer.objective();
                    int before = run.progress[index];
                    if (ledger.progress(run, index, player.getUUID(), count)) applied = run.progress[index] - before;
                }
                for (var item : transfer.deposited()) {
                    int taken = Math.min(applied, item.count());
                    applied -= taken;
                    if (taken > 0 && run != null && run.contract != null) {
                        run.deposits.computeIfAbsent(player.getUUID(), ignored -> new ArrayList<>())
                                .add(new ItemAmount(item.item(), taken, item.stack()));
                    }
                    if (taken < item.count() && !item.item().equals("ffb:sealed_parcel"))
                        ledger.parcel(player.getUUID(), new Reward(
                                List.of(new ItemAmount(item.item(), item.count() - taken, item.stack())), 0, 0, List.of()));
                }
            }
            case FUNDING -> {
                var contract = transfer.contract();
                if (contract.expires() <= now() || !ledger.state.boards.containsKey(contract.board())
                        || !ledger.uniqueContract(contract.board(), contract.quest()))
                    ledger.parcel(contract.owner(), contract.quest().reward());
                else ledger.state.contracts.put(contract.id(), contract);
            }
            case PARCEL -> replaceParcel(transfer.parcel(), player.getUUID(), transfer.remainder());
        }
        ledger.state.transfers.remove(player.getUUID());
        ledger.save();
    }

    boolean hasRewards(UUID player) {
        return ledger.state.parcels.values().stream().anyMatch(parcel -> parcel.recipient().equals(player));
    }

    void claim(ServerPlayer player) {
        claim(player, ignored -> {});
    }

    void claim(ServerPlayer player, java.util.function.Consumer<String> feedback) {
        ledger.writable();
        recover(player);
        var parcels = ledger.state.parcels.values().stream().filter(parcel -> parcel.recipient().equals(player.getUUID())).toList();
        if (parcels.isEmpty()) {
            report(player, feedback, "You have no pending quest rewards.");
            return;
        }
        for (var initial : parcels) {
            var reward = initial.reward();
            var credit = QuestInventory.give(player, reward.items());
            if (!credit.slots().isEmpty() || reward.experience() > 0) {
                begin(player, new Transfer(UUID.randomUUID(), player.getUUID(), TransferKind.PARCEL,
                        credit.slots(), null, 0, List.of(), null, initial.id(),
                        new Reward(credit.remaining(), 0, reward.denar(), reward.commands()), reward.experience()));
            }
            var parcel = ledger.state.parcels.get(initial.id());
            if (parcel == null) continue;
            reward = parcel.reward();
            if (reward.denar() > 0) {
                companions.credit(player, parcel.id(), reward.denar());
                reward = new Reward(reward.items(), 0, 0, reward.commands());
                replaceParcel(parcel.id(), player.getUUID(), reward);
                ledger.save();
            }
            for (var command : List.copyOf(reward.commands())) {
                var remaining = reward.commands().subList(1, reward.commands().size());
                reward = new Reward(reward.items(), 0, 0, remaining);
                // An arbitrary command cannot provide a retry receipt. Checkpoint before execution.
                replaceParcel(parcel.id(), player.getUUID(), reward);
                ledger.save();
                String expanded = command.replace("{player}", player.getGameProfile().getName())
                        .replace("{uuid}", player.getUUID().toString());
                try {
                    server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), expanded);
                } catch (RuntimeException ex) {
                    QuestBoardMod.LOGGER.error("Quest command reward failed for parcel {}.", parcel.id(), ex);
                    message(player, "A quest command reward failed. Contact an administrator.");
                }
            }
        }
        report(player, feedback, hasRewards(player.getUUID()) ? "Some reward items are still pending. Make room and claim again."
                : "Quest rewards claimed.");
    }

    private void replaceParcel(UUID id, UUID player, Reward remainder) {
        if (remainder.empty()) ledger.state.parcels.remove(id);
        else ledger.state.parcels.put(id, new Parcel(id, player, remainder));
    }

    void turnIn(ServerPlayer player, UUID id, String board) {
        recover(player);
        var run = ledger.requireRun(id, player.getUUID());
        var roster = ledger.turnIn(id, board, player.getUUID(), now());
        for (UUID member : roster) {
            var online = server.getPlayerList().getPlayer(member);
            if (online != null) {
                message(online, "Quest complete: " + run.quest.title());
                if (hasRewards(member)) message(online, "Your quest rewards are ready to claim.");
            }
        }
    }
}
