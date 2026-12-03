package dev.fantasyfeudalism.questboard;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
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
    private final Path config = FMLPaths.CONFIGDIR.get().resolve("ffb/quest-board.json");
    private boolean loggedTickError;

    QuestRuntime(MinecraftServer server) throws IOException {
        this.server = server;
        companions = new CompanionMods(server);
        var catalog = QuestCatalog.read(config);
        validate(catalog);
        ledger = new QuestLedger(server.getWorldPath(LevelResource.ROOT).resolve("ffb/quests.json"),
                catalog, companions, this);
    }

    void reload() throws IOException {
        var catalog = QuestCatalog.read(config);
        validate(catalog);
        ledger.catalog = catalog;
        ledger.tick(now());
    }

    private void validate(QuestCatalog catalog) {
        for (var definitions : List.of(catalog.quests(), catalog.templates())) {
            for (var quest : definitions) {
                for (var objective : quest.objectives()) {
                    if (objective.area() != null && level(objective.area().dimension()) == null)
                        throw new IllegalArgumentException(quest.id() + ": unknown dimension " + objective.area().dimension());
                    if (objective.kind() == Kind.EXPLORATION || objective.kind() == Kind.ESCORT) continue;
                    var key = ResourceLocation.parse(objective.target());
                    boolean exists = objective.acceptsItems() ? BuiltInRegistries.ITEM.containsKey(key)
                            : BuiltInRegistries.ENTITY_TYPE.containsKey(key);
                    if (!exists || objective.target().equals("minecraft:air"))
                        throw new IllegalArgumentException(quest.id() + ": unknown objective target " + objective.target());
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
            ledger.tick(now());
            notifyFailures(player);
            recover(player);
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

    void killed(LivingDeathEvent event) {
        if (!(event.getSource().getEntity() instanceof ServerPlayer player) || player.isSpectator()) return;
        var victim = event.getEntity();
        String target = BuiltInRegistries.ENTITY_TYPE.getKey(victim.getType()).toString();
        String name = victim.hasCustomName() ? victim.getCustomName().getString() : "";
        act(player, () -> {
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
                    if (objective.matchesKill(target, name, victim.getUUID()) && inArea(objective.area(), victim))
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
        if (!objective.acceptsItems()) throw new IllegalArgumentException("That objective does not accept items.");
        if (objective.kind() == Kind.DELIVERY && (run.board.equals(board) || !BoardLocation.parse(board).inside(objective.area())))
            throw new IllegalArgumentException("Submit these supplies at a quest board in the delivery area.");
        if (objective.kind() == Kind.GATHERING && (run.quest.rules().originalBoard() || run.contract != null)
                && !run.board.equals(board)) throw new IllegalArgumentException("Submit at the original quest board.");
        if (!nearbySupport(run, player, player)) throw new IllegalArgumentException("Another participating member must be nearby.");
        var debit = QuestInventory.take(player, stack -> BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()
                .equals(objective.target()), run.targets[index] - run.progress[index]);
        if (debit.slots().isEmpty()) throw new IllegalArgumentException("You do not have the requested supplies.");
        begin(player, new Transfer(UUID.randomUUID(), player.getUUID(), TransferKind.SUBMISSION,
                debit.slots(), run.id, index, debit.items(), null, null, null, 0));
        message(player, "Supplies submitted.");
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
        if (!BuiltInRegistries.ITEM.containsKey(target) || item.equals("minecraft:air"))
            throw new IllegalArgumentException("The supply item could not be found.");
        var held = player.getMainHandItem().copy();
        if (held.isEmpty()) throw new IllegalArgumentException("Hold the reward item in your main hand.");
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
                    if (taken < item.count())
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
