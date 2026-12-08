package dev.fantasyfeudalism.questboard;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import static dev.fantasyfeudalism.questboard.QuestDefinition.*;
import static dev.fantasyfeudalism.questboard.QuestLedger.*;
import static dev.fantasyfeudalism.questboard.QuestState.*;

@GameTestHolder("ffb")
@PrefixGameTestTemplate(false)
public final class QuestBoardGameTests {
    private static final UUID A = new UUID(0, 1);
    private static final UUID B = new UUID(0, 2);
    private static final UUID C = new UUID(0, 3);
    private static final String BOARD = "test";

    @GameTest(template = "empty")
    public static void boardWorkflow(GameTestHelper test) {
        var level = test.getLevel();
        var services = QuestBoardMod.runtime(level.getServer());
        test.assertTrue(services != null, "The standalone runtime failed to start");
        CreativeModeTabs.tryRebuildTabContents(FeatureFlags.VANILLA_SET, true, level.registryAccess());
        var tab = QuestBoardMod.BOARD_TAB.get();
        var boardItem = QuestBoardMod.BOARD_ITEM.get();
        test.assertTrue(tab.getIconItem().is(boardItem), "The Quest Board tab is missing its icon");
        var creativeStack = tab.getDisplayItems().stream().filter(stack -> stack.is(boardItem)).findFirst();
        test.assertTrue(creativeStack.isPresent(), "The Quest Board is missing from its creative tab");
        var player = mockServerPlayer(test);
        level.getServer().getPlayerList().getOps().add(
                new net.minecraft.server.players.ServerOpListEntry(player.getGameProfile(), 4, false));
        var anchor = test.absolutePos(new BlockPos(3, 2, 3));
        var click = anchor.below();
        for (int x = -1; x <= 1; x++) level.setBlockAndUpdate(click.east(x), Blocks.STONE.defaultBlockState());
        player.moveTo(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 3.5, 180, 0);
        player.setItemInHand(InteractionHand.MAIN_HAND, creativeStack.orElseThrow().copy());
        var hit = new BlockHitResult(Vec3.atCenterOf(click).add(0, 0.5, 0), Direction.UP, click, false);
        var context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, player.getMainHandItem(), hit);
        test.assertTrue(QuestBoardMod.BOARD_ITEM.get().place(context).consumesAction(), "Board placement failed");
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        var state = level.getBlockState(anchor);
        test.assertTrue(QuestBoardBlock.isAnchor(state), "The center did not contain the anchor");
        var facing = state.getValue(QuestBoardBlock.FACING);
        String key = QuestRuntime.location(level, anchor);
        for (int part = 0; part < 6; part++) {
            var position = QuestBoardBlock.part(anchor, facing, part);
            var piece = level.getBlockState(position);
            test.assertTrue(piece.getValue(QuestBoardBlock.PART) == part, "Missing board part " + part);
            player.closeContainer();
            piece.useWithoutItem(level, player, new BlockHitResult(Vec3.atCenterOf(position), facing, position, false));
            test.assertTrue(player.containerMenu instanceof QuestMenu, "Part " + part + " did not open the board");
        }
        player.getInventory().setItem(1, new ItemStack(Items.IRON_INGOT, 24));
        var menu = (QuestMenu) player.containerMenu;
        var listing = menu.view();
        var data = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(),
                level.registryAccess(), net.neoforged.neoforge.network.connection.ConnectionType.NEOFORGE);
        try {
            QuestBoardView.CODEC.encode(data, listing);
            test.assertTrue(listing.equals(QuestBoardView.CODEC.decode(data)), "The client packet changed the page contents");
            test.assertTrue(!data.isReadable(), "The client packet left unread data");
        } finally {
            data.release();
        }
        test.assertTrue(listing.page() == QuestBoardView.Page.AVAILABLE, "The board did not open on the available quests page");
        var opening = new QuestBoardView.Click(menu.containerId, listing.revision(), listing.rows().getFirst().button().id());
        menu.handle(opening, player);
        test.assertTrue(menu.view().section() == QuestBoardView.Section.OVERVIEW, "A quest did not open its overview");
        var current = menu.view();
        menu.handle(opening, player);
        test.assertTrue(current.equals(menu.view()), "A stale click changed the visible page");
        menu.handle(new QuestBoardView.Click(menu.containerId + 1, current.revision(), current.actions().getFirst().id()), player);
        test.assertTrue(services.ledger.active(player.getUUID()).isEmpty(), "A click for the wrong menu accepted a quest");
        press(menu, player, menu.view().sections(), "Objectives");
        test.assertTrue(menu.view().rows().getFirst().target() == 24, "The objective page did not list the requested items");
        press(menu, player, menu.view().sections(), "Quest Rewards");
        test.assertTrue(menu.view().rows().size() == (services.companions.currencyAvailable() ? 3 : 2), "The reward page did not list all payouts");
        press(menu, player, menu.view().actions(), "Accept Personal");
        test.assertTrue(menu.view().page() == QuestBoardView.Page.LOG
                && menu.view().section() == QuestBoardView.Section.OBJECTIVES, "Acceptance did not open the active objectives");
        test.assertTrue(services.ledger.active(player.getUUID()).size() == 1, "Personal quest was not accepted");
        click(menu, player, menu.view().rows().getFirst().button());
        test.assertTrue(services.ledger.active(player.getUUID()).getFirst().ready(), "Supply submission did not finish the task");
        test.assertTrue(player.getInventory().getItem(1).isEmpty(), "Submitted items stayed in inventory");
        press(menu, player, menu.view().actions(), "Turn In Quest");
        test.assertTrue(services.ledger.active(player.getUUID()).isEmpty(), "Quest was not removed at turn-in");
        test.assertTrue(services.hasRewards(player.getUUID()) && menu.view().page() == QuestBoardView.Page.INBOX,
                "Turn-in did not record a payout and open the inbox");
        var claim = new QuestBoardView.Click(menu.containerId, menu.view().revision(), menu.view().actions().getFirst().id());
        menu.handle(claim, player);
        test.assertTrue(player.getInventory().countItem(Items.EMERALD) == 12, "Payout items were not delivered");
        test.assertTrue(player.totalExperience == 36, "Payout experience was not delivered");
        menu.handle(claim, player);
        test.assertTrue(player.getInventory().countItem(Items.EMERALD) == 12, "Payout was duplicated");
        level.destroyBlock(QuestBoardBlock.part(anchor, facing, 5), false);
        for (int part = 0; part < 6; part++)
            test.assertTrue(level.isEmptyBlock(QuestBoardBlock.part(anchor, facing, part)), "Breaking a part orphaned the board");
        test.assertTrue(!services.ledger.state.boards.containsKey(key), "Destroyed board was left in world data");
        level.getServer().getPlayerList().remove(player);
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void rotationAndReload(GameTestHelper test) throws Exception {
        var parties = new FixtureParties();
        parties.set(A, Set.of(A, B));
        var pinned = quest("pinned", Rules.DEFAULT, List.of());
        var rotating = hunt("rotating", "minecraft:skeleton", Rules.DEFAULT, List.of());
        var catalog = new QuestCatalog(false, Map.of("default", new QuestCatalog.BoardConfig(
                List.of(pinned.id()), List.of(rotating.id()), 60, 1)), List.of(pinned), List.of(rotating));
        Path path = Files.createTempDirectory("ffb-gametest").resolve("state.json");
        var ledger = new QuestLedger(path, catalog, parties, zeroRules());
        ledger.addBoard(BOARD);
        ledger.tick(100);
        var partyRun = ledger.accept(BOARD, key(ledger, rotating), A, true, 100);
        var personal = ledger.accept(BOARD, key(ledger, pinned), B, false, 100);
        test.assertTrue(!ledger.progress(partyRun, 0, C, 3), "An outsider contributed");
        ledger.progress(partyRun, 0, B, 18);
        ledger.progress(personal, 0, B, 1);
        ledger.save();
        ledger = new QuestLedger(path, catalog, parties, zeroRules());
        test.assertTrue(ledger.state.runs.get(partyRun.id).ready(), "Party progress was lost when the ledger reopened");
        test.assertTrue(ledger.state.runs.get(personal.id).progress[0] == 1, "Personal progress was lost");
        ledger.tick(60100);
        ledger = new QuestLedger(path, catalog, parties, zeroRules());
        test.assertTrue(!ledger.state.runs.containsKey(partyRun.id), "An unclaimed ready quest survived rotation");
        test.assertTrue(ledger.state.failures.equals(Map.of(A, 1, B, 1)), "Offline failure notifications were not durable");
        test.assertTrue(ledger.active(B).size() == 1, "The pinned quest was removed");
        test.assertTrue(ledger.state.parcels.isEmpty(), "A failed quest paid a reward");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void payoutAndRoster(GameTestHelper test) throws Exception {
        for (var mode : Distribution.values()) {
            var parties = new FixtureParties();
            parties.set(A, Set.of(A, B));
            var quest = quest("party", rules(mode, false, false, 0, Availability.PERMANENT, 0, 0), List.of());
            var ledger = ledger(parties, quest);
            var run = ledger.accept(BOARD, key(ledger, quest), A, true, 10);
            test.assertTrue(run.targets[0] == 18, "A two-person party did not receive six times the base objective");
            parties.set(B, Set.of(A, B, C));
            test.assertTrue(!ledger.participating(run, C), "A new member was enrolled without consent");
            test.assertTrue(ledger.progress(run, 0, A, 12), "First participant could not contribute");
            test.assertTrue(ledger.progress(run, 0, B, 6), "Second participant could not contribute");
            ledger.turnIn(run.id, BOARD, A, 20);
            int first = itemCount(ledger, A);
            int second = itemCount(ledger, B);
            int[] expected = switch (mode) {
                case INDIVIDUAL -> new int[] {10, 10};
                case SHARED -> new int[] {5, 5};
                case CONTRIBUTION -> new int[] {7, 3};
                case LEADER -> new int[] {0, 10};
            };
            test.assertTrue(Arrays.equals(new int[] {first, second}, expected), "Incorrect rewards for " + mode);
            test.assertTrue(itemCount(ledger, C) == 0, "A late party member received a payout");
            test.assertTrue(ledger.state.runs.isEmpty(), "Turn-in could be repeated");
        }
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void departureLateJoinAndProviderLoss(GameTestHelper test) throws Exception {
        var parties = new FixtureParties();
        parties.set(A, Set.of(A, B));
        var quest = quest("party", rules(Distribution.INDIVIDUAL, true, true, 0, Availability.PERMANENT, 0, 0), List.of());
        var other = hunt("other", "minecraft:skeleton", Rules.DEFAULT, List.of());
        var ledger = ledger(parties, quest, other);
        var solo = ledger.accept(BOARD, key(ledger, other), B, false, 10);
        var work = ledger.accept(BOARD, key(ledger, quest), A, true, 10);
        test.assertTrue(work.targets[0] == 18, "Enabled objective scaling did not use acceptance roster");
        ledger.progress(work, 0, A, 4);
        parties.set(A, Set.of(A, C));
        ledger.tick(20);
        test.assertTrue(!ledger.participating(work, B) && ledger.participating(solo, B), "Leaving a party affected the wrong quests");
        var joined = ledger.accept(BOARD, key(ledger, quest), C, true, 20);
        test.assertTrue(joined.id.equals(work.id) && joined.progress[0] == 4, "Joining a quest reset progress");
        ledger.progress(work, 0, A, 14);
        parties.available = false;
        ledger.tick(21);
        test.assertTrue(ledger.state.runs.containsKey(work.id) && !ledger.participating(work, A),
                "Unavailable party provider erased or opened a quest");
        parties.available = true;
        ledger.turnIn(work.id, BOARD, A, 22);
        test.assertTrue(itemCount(ledger, A) == 20, "Enabled payout scaling was not applied");
        test.assertTrue(itemCount(ledger, B) == 0 && itemCount(ledger, C) == 0, "Departed or non-contributing late member received cash");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void limitsChainsAndRefunds(GameTestHelper test) throws Exception {
        var parties = new FixtureParties();
        var first = quest("first", rules(Distribution.INDIVIDUAL, false, false, 0, Availability.LIMITED, 1, 0), List.of());
        var second = hunt("second", "minecraft:skeleton", Rules.DEFAULT, List.of(first.id()));
        var ledger = ledger(parties, first, second);
        invalid(test, () -> ledger.accept(BOARD, key(ledger, second), A, false, 1));
        var run = ledger.accept(BOARD, key(ledger, first), A, false, 1);
        invalid(test, () -> ledger.accept(BOARD, key(ledger, first), B, false, 1));
        ledger.progress(run, 0, A, 9);
        ledger.turnIn(run.id, BOARD, A, 5);
        test.assertTrue(ledger.offers(BOARD).stream().noneMatch(o -> o.quest().id().equals(first.id())), "Completed limited quest was not hidden");
        var unlocked = ledger.accept(BOARD, key(ledger, second), A, false, 5);
        test.assertTrue(unlocked != null, "Prerequisite completion did not unlock the next quest");
        UUID contractId = UUID.randomUUID();
        var contractQuest = hunt("contract", "minecraft:witch", Rules.DEFAULT, List.of());
        ledger.state.contracts.put(contractId, new Contract(contractId, BOARD, A, 10, contractQuest));
        var request = ledger.accept(BOARD, key(ledger, contractQuest), B, false, 5);
        request.deposits.put(B, List.of(new ItemAmount("minecraft:iron_ingot", 2, null)));
        invalid(test, () -> ledger.cancelContract(contractId, A));
        ledger.tick(10);
        test.assertTrue(itemCount(ledger, A) == 20, "Owner's escrow was not returned");
        test.assertTrue(itemCount(ledger, B) == 2, "Contributor's deposited supplies were not returned");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void uniqueRotationAndDifficulty(GameTestHelper test) throws Exception {
        var iron = new Objective(Kind.GATHERING, "minecraft:iron_ingot", 8, "", null, null, "");
        var area = new Area("minecraft:overworld", 10, 70, 10, 8);
        var ironDelivery = new Objective(Kind.DELIVERY, "minecraft:iron_ingot", 32, "", area, null, "");
        var coal = new Objective(Kind.GATHERING, "minecraft:coal", 4, "", null, null, "");
        var wolf = new Objective(Kind.HUNTING, "minecraft:wolf", 2, "", null, null, "");
        var wolfExtermination = new Objective(Kind.EXTERMINATION, "minecraft:wolf", 10, "", area, null, "");
        var pinned = new QuestDefinition("iron", "Iron", "", List.of(iron), Reward.EMPTY, Rules.DEFAULT, List.of(), false);
        var duplicatePinned = new QuestDefinition("iron2", "Iron again", "", List.of(ironDelivery), Reward.EMPTY, Rules.DEFAULT, List.of(), false);
        var duplicate = new QuestDefinition("duplicate", "Duplicate", "", List.of(ironDelivery, coal), Reward.EMPTY, Rules.DEFAULT, List.of(), false);
        var coalQuest = new QuestDefinition("coal", "Coal", "", List.of(coal), Reward.EMPTY, Rules.DEFAULT, List.of(), false);
        var wolfQuest = new QuestDefinition("wolf", "Wolf", "", List.of(wolf), Reward.EMPTY, Rules.DEFAULT, List.of(), false);
        var otherWolf = new QuestDefinition("wolf2", "Wolf again", "", List.of(wolfExtermination), Reward.EMPTY, Rules.DEFAULT, List.of(), false);
        var templates = List.of(duplicate, coalQuest, wolfQuest, otherWolf);
        var config = new QuestCatalog.BoardConfig(List.of(pinned.id(), duplicatePinned.id()),
                templates.stream().map(QuestDefinition::id).toList(), 60, templates.size());
        var catalog = new QuestCatalog(false, Map.of("default", config), List.of(pinned, duplicatePinned), templates);
        var parties = new FixtureParties();
        parties.set(A, Set.of(A, B, C));
        Path path = Files.createTempDirectory("ffb-unique").resolve("state.json");
        var ledger = new QuestLedger(path, catalog, parties, zeroRules());
        ledger.addBoard(BOARD);
        ledger.tick(100);
        for (int i = 0; i < 10; i++) {
            var offers = ledger.offers(BOARD);
            test.assertTrue(offers.size() == 3, "The board failed to select all three unique requirements");
            var keys = offers.stream().flatMap(offer -> offer.quest().objectives().stream()).map(Objective::requirementKey).toList();
            test.assertTrue(Set.copyOf(keys).size() == keys.size(), "The rotation contained overlapping objective requirements");
            test.assertTrue(ledger.board(BOARD).posted.size() == 2, "A duplicate was actually stored in the rotation");
            ledger.tick(60100L + 60000L * i);
        }
        var party = ledger.accept(BOARD, key(ledger, pinned), A, true, 700000);
        test.assertTrue(party.targets[0] == 72, "Tripled requirements did not also multiply by all three party members");
        // Simulate a legacy world whose previous rotation included an overlapping item request.
        ledger.board(BOARD).posted.put(duplicate.id(), duplicate);
        ledger.save();
        ledger = new QuestLedger(path, catalog, parties, zeroRules());
        test.assertTrue(ledger.offers(BOARD).stream().noneMatch(o -> o.quest().id().equals(duplicate.id())), "A legacy duplicate appeared after reloading");
        test.assertTrue(!ledger.uniqueContract(BOARD, duplicatePinned), "An overlapping funded contract could be posted");
        test.assertTrue(ledger.state.runs.get(party.id).targets[0] == 72, "Reopening the ledger multiplied active requirements again");
        test.assertTrue(new Objective(Kind.EXPLORATION, null, 1, "", area, null, "").requiredAmount(3) == 1,
                "An exploration objective became impossible");
        test.assertTrue(new Objective(Kind.BOUNTY, "minecraft:witch", 1, "", null, UUID.randomUUID(), "").requiredAmount(3) == 1,
                "A specific creature objective became impossible");
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void optionalProviders(GameTestHelper test) throws Exception {
        var level = test.getLevel();
        var runtime = QuestBoardMod.runtime(level.getServer());
        boolean ffa = ModList.get().isLoaded("ffa");
        boolean ftb = ModList.get().isLoaded("ftbteams");
        if (!ffa && !ftb) {
            test.assertTrue(runtime.companions.preferred(A) == null, "A party provider appeared without a companion mod");
            test.succeed();
            return;
        }
        var player = mockServerPlayer(test);
        PartyRef administration = null;
        if (ffa) {
            var type = Class.forName("dev.fantasyfeudalism.administration.Administration");
            Object app = type.getField("INSTANCE").get(null);
            Object chats = type.getField("groupChats").get(app);
            chats.getClass().getMethod("create", ServerPlayer.class).invoke(chats, player);
            var party = runtime.companions.preferred(player.getUUID());
            test.assertTrue(party != null && party.ref().provider().equals("ffa")
                    && party.members().equals(Set.of(player.getUUID())), "Failed to read an actual Administration party");
            administration = party.ref();
            test.assertTrue(runtime.companions.current(administration).leader().equals(player.getUUID()), "Incorrect Administration leader");
            UUID transaction = UUID.randomUUID();
            Object storage = type.getField("storage").get(app);
            var findAccount = storage.getClass().getMethod("player", UUID.class);
            Object account = findAccount.invoke(storage, player.getUUID());
            long previous = account.getClass().getField("balance").getLong(account);
            runtime.companions.credit(player, transaction, 3);
            runtime.companions.credit(player, transaction, 3);
            account = findAccount.invoke(storage, player.getUUID());
            long balance = account.getClass().getField("balance").getLong(account);
            test.assertTrue(balance == previous + 3, "Denar payment failed or was duplicated");
        }
        if (ftb) {
            var apiType = Class.forName("dev.ftb.mods.ftbteams.api.FTBTeamsAPI");
            var api = apiType.getMethod("api");
            var manager = api.getReturnType().getMethod("getManager");
            Object teams = manager.invoke(api.invoke(null));
            var method = Arrays.stream(manager.getReturnType().getMethods())
                    .filter(m -> m.getName().equals("createPartyTeam") && m.getParameterCount() == 4).findFirst().orElseThrow();
            method.invoke(teams, player, "Quest board test", null, null);
            var party = runtime.companions.preferred(player.getUUID());
            test.assertTrue(party != null && party.ref().provider().equals("ftbteams")
                    && party.leader().equals(player.getUUID()), "FTB Teams did not take priority over the fallback");
            if (administration != null)
                test.assertTrue(runtime.companions.current(administration).leader().equals(player.getUUID()),
                        "An existing Administration party lookup changed after creating an FTB party");
        }
        level.getServer().getPlayerList().remove(player);
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void inventoryRetryAndEscrow(GameTestHelper test) throws Exception {
        var level = test.getLevel();
        var runtime = QuestBoardMod.runtime(level.getServer());
        var owner = mockServerPlayer(test);
        UUID ownerId = owner.getUUID();
        var journal = new Transfer(UUID.randomUUID(), ownerId, TransferKind.PARCEL,
                List.of(), null, 0, List.of(), null, UUID.randomUUID(), Reward.EMPTY, 9);
        QuestInventory.apply(owner, journal);
        QuestInventory.apply(owner, journal);
        test.assertTrue(owner.totalExperience == 9, "Replaying a saved inventory receipt duplicated XP");
        if (ModList.get().isLoaded("villagerscontract")) {
            var bell = test.absolutePos(new BlockPos(2, 2, 2));
            level.setBlockAndUpdate(bell, Blocks.BELL.defaultBlockState());
            var villageType = Class.forName("dev.villagerscontract.VillageBells");
            Object villages = villageType.getMethod("get", net.minecraft.server.level.ServerLevel.class).invoke(null, level);
            var register = villageType.getDeclaredMethod("register", BlockPos.class);
            register.setAccessible(true);
            Object village = register.invoke(villages, bell);
            var claim = villageType.getDeclaredMethod("claim", village.getClass(), BlockPos.class, UUID.class, String.class);
            claim.setAccessible(true);
            claim.invoke(villages, village, bell, ownerId, "Quest Board test");
            var settlement = runtime.companions.settlement(level, bell);
            test.assertTrue(settlement != null && settlement.owner().equals(ownerId), "Live settlement ownership was not read");
            var rank = village.getClass().getDeclaredField("rank");
            rank.setAccessible(true);
            rank.set(village, rank.getType().getEnumConstants()[2]);
            String key = QuestRuntime.location(level, bell);
            runtime.ledger.addBoard(key);
            test.assertTrue(runtime.rank(key) == 2, "Settlement rank did not unlock tiered quests");
            owner.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.EMERALD, 5));
            runtime.post(owner, key, "minecraft:carrot", 2, 5, 60, "Road Patrol Supplies");
            test.assertTrue(owner.getMainHandItem().isEmpty(), "Funding left items in the owner's inventory");
            var contract = runtime.ledger.state.contracts.values().stream().filter(c -> c.owner().equals(ownerId)).findFirst().orElseThrow();
            var offer = runtime.ledger.offers(key).stream().filter(o -> contract.id().equals(o.contract())).findFirst().orElseThrow();
            invalid(test, () -> runtime.ledger.accept(key, offer.key(), ownerId, false, QuestRuntime.now()));
            var worker = mockServerPlayer(test);
            worker.moveTo(bell.getX() + 1.5, bell.getY(), bell.getZ() + 0.5, 0, 0);
            worker.getInventory().setItem(1, new ItemStack(Items.CARROT, 6));
            var run = runtime.ledger.accept(key, offer.key(), worker.getUUID(), false, QuestRuntime.now());
            runtime.submit(worker, run.id, 0, key);
            runtime.turnIn(worker, run.id, key);
            runtime.claim(worker);
            runtime.claim(owner);
            test.assertTrue(worker.getInventory().countItem(Items.EMERALD) == 5, "Worker did not receive the escrow");
            test.assertTrue(owner.getInventory().countItem(Items.CARROT) == 6, "Owner did not receive the submitted goods");
            test.assertTrue(!runtime.ledger.state.contracts.containsKey(contract.id()), "Completed contract was not removed");
            level.getServer().getPlayerList().remove(worker);
            runtime.ledger.removeBoard(key);
        }
        level.getServer().getPlayerList().remove(owner);
        test.succeed();
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void stagedObjectives(GameTestHelper test) {
        var level = test.getLevel();
        var runtime = QuestBoardMod.runtime(level.getServer());
        var profile = new com.mojang.authlib.GameProfile(UUID.randomUUID(), "QuestObjective");
        var cookie = net.minecraft.server.network.CommonListenerCookie.createInitial(profile, false);
        var player = new ServerPlayer(level.getServer(), level, profile, cookie.clientInformation());
        var connection = new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        new io.netty.channel.embedded.EmbeddedChannel(connection);
        level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        player.gameMode.changeGameModeForPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var origin = test.absolutePos(new BlockPos(2, 2, 2));
        var destination = test.absolutePos(new BlockPos(5, 2, 5));
        for (var foot : List.of(origin.below(), destination.below())) level.setBlockAndUpdate(foot, Blocks.STONE.defaultBlockState());
        var start = new Area(QuestRuntime.dimension(level), origin.getX(), origin.getY(), origin.getZ(), 1);
        var end = new Area(QuestRuntime.dimension(level), destination.getX(), destination.getY(), destination.getZ(), 1);
        String board = QuestRuntime.location(level, origin), delivery = QuestRuntime.location(level, destination);
        var definition = new QuestDefinition("staged", "Staged test", "", List.of(
                new Objective(Kind.EXTERMINATION, "minecraft:skeleton", 1, "", start, null, ""),
                new Objective(Kind.BOUNTY, "minecraft:zombie", 1, "The Watchman", null, null, ""),
                new Objective(Kind.DELIVERY, "minecraft:bread", 2, "", end, null, ""),
                new Objective(Kind.EXPLORATION, null, 1, "", end, null, "Find the destination.")),
                Reward.EMPTY, Rules.DEFAULT, List.of(), true);
        var previous = runtime.ledger.catalog;
        var profiles = new java.util.LinkedHashMap<>(previous.boards());
        profiles.put("staged_test", new QuestCatalog.BoardConfig(List.of(definition.id()), List.of(), 0, 0));
        var handwritten = new java.util.ArrayList<>(previous.quests());
        handwritten.add(definition);
        runtime.ledger.catalog = new QuestCatalog(previous.settlements(), profiles, handwritten, previous.templates());
        runtime.ledger.addBoard(board);
        runtime.ledger.bind(board, "staged_test", QuestRuntime.now());
        runtime.ledger.addBoard(delivery);
        var offer = runtime.ledger.offers(board).getFirst();
        var run = runtime.ledger.accept(board, offer.key(), player.getUUID(), false, QuestRuntime.now());
        runtime.ledger.catalog = previous;
        var far = test.spawn(net.minecraft.world.entity.EntityType.SKELETON, new BlockPos(5, 2, 5));
        far.hurt(player.damageSources().playerAttack(player), 100);
        test.assertTrue(run.progress[0] == 0, "An out-of-area kill counted");
        var namedEarly = test.spawn(net.minecraft.world.entity.EntityType.ZOMBIE, new BlockPos(3, 2, 2));
        namedEarly.setCustomName(net.minecraft.network.chat.Component.literal("The Watchman"));
        namedEarly.hurt(player.damageSources().playerAttack(player), 100);
        test.assertTrue(run.progress[1] == 0, "A locked stage was credited");
        var close = test.spawn(net.minecraft.world.entity.EntityType.SKELETON, new BlockPos(2, 2, 2));
        close.hurt(player.damageSources().playerAttack(player), 100);
        test.assertTrue(run.progress[0] == 1, "A qualifying kill did not count");
        for (int i = 0; i < 2; i++) {
            var extra = test.spawn(net.minecraft.world.entity.EntityType.SKELETON, new BlockPos(2, 2, 2));
            extra.hurt(player.damageSources().playerAttack(player), 100);
        }
        test.assertTrue(run.progress[0] == 3, "The extermination target was not tripled");
        var named = test.spawn(net.minecraft.world.entity.EntityType.ZOMBIE, new BlockPos(3, 2, 2));
        named.setCustomName(net.minecraft.network.chat.Component.literal("The Watchman"));
        named.hurt(player.damageSources().playerAttack(player), 100);
        test.assertTrue(run.progress[1] == 1, "Named bounty did not count");
        player.getInventory().setItem(1, new ItemStack(Items.BREAD, 6));
        invalid(test, () -> runtime.submit(player, run.id, 2, board));
        runtime.submit(player, run.id, 2, delivery);
        test.assertTrue(run.progress[2] == 6, "Delivery did not record progress");
        player.moveTo(destination.getX() + 0.5, destination.getY(), destination.getZ() + 0.5, 0, 0);
        test.succeedWhen(() -> {
            test.assertTrue(run.ready(), "Exploration did not complete the staged quest");
            runtime.turnIn(player, run.id, delivery);
            runtime.ledger.removeBoard(board);
            runtime.ledger.removeBoard(delivery);
            level.getServer().getPlayerList().remove(player);
        });
    }

    @GameTest(template = "empty", timeoutTicks = 100)
    public static void courierAndSmuggler(GameTestHelper test) {
        var level = test.getLevel();
        var runtime = QuestBoardMod.runtime(level.getServer());
        var profile = new com.mojang.authlib.GameProfile(UUID.randomUUID(), "ParcelTest");
        var cookie = net.minecraft.server.network.CommonListenerCookie.createInitial(profile, false);
        var player = new ServerPlayer(level.getServer(), level, profile, cookie.clientInformation());
        var connection = new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        new io.netty.channel.embedded.EmbeddedChannel(connection);
        level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        player.gameMode.changeGameModeForPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var origin = test.absolutePos(new BlockPos(2, 2, 2));
        var destination = test.absolutePos(new BlockPos(5, 2, 5));
        String board = QuestRuntime.location(level, origin), delivery = QuestRuntime.location(level, destination);
        var area = new Area(QuestRuntime.dimension(level), destination.getX(), destination.getY(), destination.getZ(), 1);
        var courier = new QuestDefinition("courier_test", "Courier", "", List.of(
                new Objective(Kind.PARCEL, null, 1, "", area, null, "")), Reward.EMPTY, Rules.DEFAULT, List.of(), false);
        var smuggler = new QuestDefinition("smuggler_test", "Smuggler", "", List.of(
                new Objective(Kind.SMUGGLE, null, 1, "", area, null, "")), Reward.EMPTY, Rules.DEFAULT, List.of(), false);
        var previous = runtime.ledger.catalog;
        try {
            var profiles = new java.util.LinkedHashMap<>(previous.boards());
            profiles.put("courier_test", new QuestCatalog.BoardConfig(List.of(courier.id(), smuggler.id()), List.of(), 0, 0));
            var handwritten = new java.util.ArrayList<>(previous.quests());
            handwritten.addAll(List.of(courier, smuggler));
            runtime.ledger.catalog = new QuestCatalog(previous.settlements(), profiles, handwritten, previous.templates());
            runtime.ledger.addBoard(board);
            runtime.ledger.bind(board, "courier_test", QuestRuntime.now());
            test.assertTrue(runtime.ledger.offers(board).isEmpty(), "An unconfigured destination board was offered");
            runtime.ledger.addBoard(delivery);
            var run = runtime.accept(player, board, runtime.ledger.offers(board).stream().filter(offer -> offer.quest().equals(courier)).findFirst().orElseThrow().key(), false);
            test.assertTrue(player.getInventory().countItem(QuestBoardMod.SEALED_PARCEL.get()) == 1, "A physical parcel was not issued");
            invalid(test, () -> runtime.submit(player, run.id, 0, board));
            runtime.submit(player, run.id, 0, delivery);
            test.assertTrue(run.ready(), "Delivery did not complete the parcel objective");
            test.assertTrue(player.getInventory().countItem(QuestBoardMod.SEALED_PARCEL.get()) == 0, "Parcel was not consumed");
            runtime.turnIn(player, run.id, board);
            // Use only smuggling after the courier to avoid two postings with the same destination.
            profiles.put("smuggler_only", new QuestCatalog.BoardConfig(List.of(smuggler.id()), List.of(), 0, 0));
            runtime.ledger.catalog = new QuestCatalog(previous.settlements(), profiles, handwritten, previous.templates());
            runtime.ledger.bind(board, "smuggler_only", QuestRuntime.now());
            var illegal = runtime.accept(player, board, runtime.ledger.offers(board).stream().filter(offer -> offer.quest().equals(smuggler)).findFirst().orElseThrow().key(), false);
            runtime.died(player);
            test.assertTrue(!runtime.ledger.state.runs.containsKey(illegal.id), "A smuggling quest survived death before delivery");
        } finally {
            runtime.ledger.removeBoard(board);
            runtime.ledger.removeBoard(delivery);
            runtime.ledger.catalog = previous;
            level.getServer().getPlayerList().remove(player);
        }
        test.succeed();
    }

    @GameTest(template = "empty")
    public static void bossEncounterAdvancement(GameTestHelper test) {
        var level = test.getLevel();
        var server = level.getServer();
        var profile = new com.mojang.authlib.GameProfile(UUID.randomUUID(), "BossGateTest");
        var cookie = net.minecraft.server.network.CommonListenerCookie.createInitial(profile, false);
        var player = new ServerPlayer(server, level, profile, cookie.clientInformation());
        var connection = new net.minecraft.network.Connection(net.minecraft.network.protocol.PacketFlow.SERVERBOUND);
        new io.netty.channel.embedded.EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        var warden = test.spawn(net.minecraft.world.entity.EntityType.WARDEN, new BlockPos(3, 2, 3));
        try {
            player.gameMode.changeGameModeForPlayer(net.minecraft.world.level.GameType.CREATIVE);
            var advancement = new BossAdvancements(server);
            String id = "ffb:bosses/encounter_warden";
            test.assertTrue(server.getAdvancements().get(net.minecraft.resources.ResourceLocation.parse(id)) != null,
                    "Warden encounter advancement failed to load");
            advancement.encounter(player, warden);
            test.assertTrue(!advancement.has(player.getUUID(), id), "Creative encounter granted boss access");
            player.gameMode.changeGameModeForPlayer(net.minecraft.world.level.GameType.SURVIVAL);
            advancement.encounter(player, warden);
            test.assertTrue(advancement.has(player.getUUID(), id), "Survival encounter did not grant the real advancement");
            test.assertTrue(warden.isAlive(), "Boss must not have to be defeated to unlock quests");
        } finally {
            warden.discard();
            server.getPlayerList().remove(player);
        }
        test.succeed();
    }

    private static void press(QuestMenu menu, ServerPlayer player, List<QuestBoardView.Button> buttons, String label) {
        click(menu, player, buttons.stream().filter(button -> button.label().equals(label)).findFirst().orElseThrow());
    }

    private static void click(QuestMenu menu, ServerPlayer player, QuestBoardView.Button button) {
        menu.handle(new QuestBoardView.Click(menu.containerId, menu.view().revision(), button.id()), player);
    }

    private static int itemCount(QuestLedger ledger, UUID player) {
        return ledger.state.parcels.values().stream().filter(p -> p.recipient().equals(player))
                .flatMap(p -> p.reward().items().stream()).mapToInt(ItemAmount::count).sum();
    }

    // These tests need an actual ServerPlayer in the level, including its menu and connection.
    // Minecraft 1.21.1 still provides this fixture; makeMockPlayer only returns a Player.
    // Keep the deprecated API isolated until upgrading to a version with a suitable replacement.
    @SuppressWarnings("removal")
    private static ServerPlayer mockServerPlayer(GameTestHelper test) {
        return test.makeMockServerPlayerInLevel();
    }

    private static void invalid(GameTestHelper test, Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        test.fail("An invalid quest action was accepted");
    }

    private static Eligibility zeroRules() {
        return new Eligibility() {
            public int rank(String board) { return 0; }
            public int reputation(UUID player, String board) { return 0; }
        };
    }

    private static QuestLedger ledger(FixtureParties parties, QuestDefinition... quests) throws Exception {
        var grouped = List.of(quests);
        var config = new QuestCatalog.BoardConfig(grouped.stream().map(QuestDefinition::id).toList(), List.of(), 0, 0);
        var catalog = new QuestCatalog(false, Map.of("default", config), grouped, List.of());
        var result = new QuestLedger(Files.createTempDirectory("ffb-gametest").resolve("state.json"), catalog, parties, zeroRules());
        result.addBoard(BOARD);
        return result;
    }

    private static String key(QuestLedger ledger, QuestDefinition quest) {
        return ledger.offers(BOARD).stream().filter(offer -> offer.quest().equals(quest)).findFirst().orElseThrow().key();
    }

    private static QuestDefinition quest(String id, Rules rules, List<String> prerequisites) {
        return hunt(id, "minecraft:zombie", rules, prerequisites);
    }

    private static QuestDefinition hunt(String id, String type, Rules rules, List<String> prerequisites) {
        return new QuestDefinition(id, id, "", List.of(new Objective(Kind.HUNTING, type, 3, "", null, null, "")),
                new Reward(List.of(new ItemAmount("minecraft:emerald", 10, null)), 0, 0, List.of()), rules, prerequisites, false);
    }

    private static Rules rules(Distribution distribution, boolean late, boolean scaleRewards,
            int minimum, Availability availability, int completionLimit, long cooldown) {
        return new Rules(true, true, 1, 32, scaleRewards, minimum, 0, late,
                availability, distribution, cooldown, 0, 0, completionLimit, false, 0, 0);
    }

    private static final class FixtureParties implements Parties {
        private final PartyRef ref = new PartyRef("test", UUID.randomUUID());
        private Party party;
        boolean available = true;

        void set(UUID leader, Set<UUID> roster) { party = new Party(ref, leader, roster); }

        @Override
        public Party preferred(UUID player) { return available && party != null && party.members().contains(player) ? party : null; }

        @Override
        public Party current(PartyRef ref) { return available && ref.equals(this.ref) ? party : null; }
    }
}
