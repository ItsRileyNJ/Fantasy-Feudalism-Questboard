package dev.fantasyfeudalism.questboard;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import static dev.fantasyfeudalism.questboard.QuestBoardView.*;
import static dev.fantasyfeudalism.questboard.QuestState.*;

final class QuestMenu extends AbstractContainerMenu {
    private static final int PAGE_SIZE = 5;
    private final ServerPlayer player;
    private final QuestRuntime runtime;
    private final BlockPos anchor;
    private final String board;
    private final boolean logOnly;
    private Page page;
    private Section section = Section.LIST;
    private int index;
    private int listIndex;
    private String posting;
    private UUID runId;
    private boolean confirmAbandon;
    private String notice = "";
    private int revision;
    private int lastRefresh = -10;
    private List<Control> controls = List.of();
    private QuestBoardView view;
    private QuestBoardView sent;
    private String sheetIdentity = "";

    private record Control(String key, Runnable callback) {}

    static void open(ServerPlayer player, QuestRuntime runtime, BlockPos anchor, boolean logOnly) {
        player.openMenu(new SimpleMenuProvider((id, inventory, owner) ->
                new QuestMenu(id, player, runtime, anchor, logOnly),
                Component.literal(logOnly ? "Quest Log" : "Quest Board")));
    }

    static QuestMenu client(int id, Inventory inventory) {
        return new QuestMenu(id, null, null, null, false);
    }

    private QuestMenu(int id, ServerPlayer player, QuestRuntime runtime, BlockPos anchor, boolean logOnly) {
        super(QuestBoardMod.MENU.get(), id);
        this.player = player;
        this.runtime = runtime;
        this.anchor = anchor;
        board = anchor == null ? null : QuestRuntime.location(player.serverLevel(), anchor);
        this.logOnly = logOnly;
        page = logOnly ? Page.LOG : Page.AVAILABLE;
        if (runtime != null) rebuild();
    }

    @Override
    public boolean stillValid(Player viewer) {
        if (runtime == null) return true;
        if (viewer != player || !player.isAlive() || player.isSpectator()) return false;
        if (logOnly) return true;
        return QuestRuntime.location(player.serverLevel(), anchor).equals(board)
                && player.distanceToSqr(Vec3.atCenterOf(anchor)) <= 64
                && QuestBoardBlock.isAnchor(player.serverLevel().getBlockState(anchor))
                && runtime.ledger.state.boards.containsKey(board);
    }

    @Override
    public ItemStack quickMoveStack(Player viewer, int slot) { return ItemStack.EMPTY; }

    @Override
    public void broadcastChanges() {
        super.broadcastChanges();
        if (runtime == null || !stillValid(player)) return;
        int tick = runtime.server.getTickCount();
        if (tick - lastRefresh >= 10) {
            lastRefresh = tick;
            rebuild();
            sync();
        }
    }

    void handle(Click click, ServerPlayer sender) {
        if (runtime == null || sender.containerMenu != this || click.containerId() != containerId || !stillValid(sender)) return;
        rebuild();
        int button = click.button();
        if (click.revision() == revision && button >= 0 && button < controls.size()) {
            notice = "";
            runtime.act(sender, controls.get(button).callback(), message -> notice = message == null ? "" : message);
            rebuild();
        }
        sync();
    }

    QuestBoardView view() { return view; }

    void receive(QuestBoardView update) {
        if (runtime == null && update.containerId() == containerId) view = update;
    }

    private void sync() {
        if (player.containerMenu == this && player.connection.hasChannel(QuestBoardView.TYPE.id())
                && !view.equals(sent)) {
            PacketDistributor.sendToPlayer(player, view);
            sent = view;
        }
    }

    private void rebuild() {
        Run active = runId == null ? null : runtime.ledger.state.runs.get(runId);
        if (active != null && !runtime.ledger.participating(active, player.getUUID())) active = null;
        QuestLedger.Offer offer = posting == null ? null : runtime.ledger.offers(board, player.getUUID()).stream()
                .filter(candidate -> candidate.key().equals(posting)).findFirst().orElse(null);
        if (runId != null && active == null || posting != null && offer == null) closeDetail();

        var sheet = new Sheet();
        if (!logOnly) sheet.tabs.add(tab(sheet, Page.AVAILABLE, "Available Quests"));
        sheet.tabs.add(tab(sheet, Page.LOG, "Quest Log"));
        sheet.tabs.add(tab(sheet, Page.INBOX, "Rewards"));
        if (section == Section.LIST) {
            renderList(sheet);
        } else {
            sheet.back = sheet.button("back:" + selection(), "Back", this::closeDetail);
            sheet.sections.add(section(sheet, Section.OVERVIEW, "Overview"));
            sheet.sections.add(section(sheet, Section.OBJECTIVES, "Objectives"));
            sheet.sections.add(section(sheet, Section.REWARDS, "Quest Rewards"));
            if (active != null) renderRun(sheet, active);
            else renderPosting(sheet, offer);
        }
        String identity = page + "/" + section + "/" + selection() + "/" + index;
        if (!identity.equals(sheetIdentity) || !keys(controls).equals(keys(sheet.controls))) revision++;
        sheetIdentity = identity;
        controls = List.copyOf(sheet.controls);
        view = sheet.snapshot();
    }

    private static List<String> keys(List<Control> actions) {
        return actions.stream().map(Control::key).toList();
    }

    private String selection() { return runId == null ? posting : runId.toString(); }

    private Button tab(Sheet sheet, Page target, String label) {
        return page == target ? disabled(label, "Current page")
                : sheet.button("tab:" + target, label, () -> navigate(target));
    }

    private Button section(Sheet sheet, Section target, String label) {
        return section == target ? disabled(label, "Current page") : sheet.button("section:" + target, label, () -> {
            section = target;
            index = 0;
        });
    }

    private void renderList(Sheet sheet) {
        switch (page) {
            case AVAILABLE -> {
                sheet.heading = "Available Quests";
                long rotation = runtime.ledger.board(board).nextRotation;
                sheet.summary = rotation > 0 ? "Board refresh in " + remaining(rotation) : "";
                var offers = runtime.ledger.offers(board, player.getUUID());
                for (var offer : sheet.slice(offers)) {
                    String type = offer.rotating() ? "Rotating job" : offer.contract() == null ? "Pinned quest" : "Funded contract";
                    var open = sheet.button("offer:" + offer.key() + ":" + offer.quest().hashCode(), offer.quest().title(), () -> {
                        openDetail();
                        posting = offer.key();
                    });
                    sheet.rows.add(new Row(offer.quest().title(), type, 0, 0, open));
                }
                if (offers.isEmpty()) sheet.description = "No quests are available to you here.";
            }
            case LOG -> {
                sheet.heading = "Quest Log";
                var active = runtime.ledger.active(player.getUUID());
                for (var run : sheet.slice(active)) {
                    String info = (run.party == null ? "Personal" : "Party") + " · " + (run.ready() ? "Ready to turn in" : "In progress");
                    var open = sheet.button("run:" + run.id, run.quest.title(), () -> {
                        openDetail();
                        runId = run.id;
                    });
                    sheet.rows.add(new Row(run.quest.title(), info, 0, 0, open));
                }
                if (active.isEmpty()) sheet.description = "You have no active quests.";
            }
            case INBOX -> {
                sheet.heading = "Pending Rewards";
                var parcels = runtime.ledger.state.parcels.values().stream()
                        .filter(parcel -> parcel.recipient().equals(player.getUUID())).toList();
                var rewards = parcels.stream().flatMap(parcel -> rewardLines(parcel.reward()).stream()).toList();
                for (var reward : sheet.slice(rewards)) sheet.rows.add(new Row(reward, "", 0, 0, null));
                if (rewards.isEmpty()) sheet.description = "You have no rewards to claim.";
                else sheet.actions.add(sheet.button("claim", "Claim Rewards", () ->
                        runtime.claim(player, message -> notice = message == null ? "" : message)));
            }
        }
    }

    private void renderPosting(Sheet sheet, QuestLedger.Offer offer) {
        var quest = offer.quest();
        var rules = quest.rules();
        sheet.heading = quest.title();
        sheet.summary = offer.rotating() ? "Rotating job" : offer.contract() == null ? "Pinned quest" : "Funded contract";
        if (section == Section.OVERVIEW) {
            var details = new ArrayList<String>();
            if (offer.rotating()) details.add("Expires when the board refreshes.");
            if (rules.originalBoard()) details.add("Return to this board.");
            if (rules.reputation() > 0) details.add("Required reputation: " + rules.reputation());
            if (rules.settlementRank() > 0) details.add("Required settlement rank: " + rules.settlementRank());
            if (!quest.prerequisites().isEmpty()) details.add("Prerequisites: " + String.join(", ", quest.prerequisites()));
            if (rules.timeLimitSeconds() > 0) details.add("Time limit: " + rules.timeLimitSeconds() + " seconds");
            details.add("See Objectives for required counts. Party quests scale with member count.");
            sheet.description = description(quest, details);
        }
        if (section == Section.OBJECTIVES) renderObjectives(sheet, quest, null);
        if (section == Section.REWARDS) renderRewards(sheet, quest, rules.party());
        if (rules.personal()) sheet.actions.add(sheet.button("accept-personal:" + offer.key() + ":" + quest.hashCode(), "Accept Personal",
                () -> accept(offer, false)));
        if (rules.party()) {
            var party = runtime.ledger.preferred(player.getUUID());
            if (party == null) sheet.actions.add(disabled("Accept Party", "Join a party first."));
            else if (!runtime.ledger.partyAdvancementEligible(offer, party, player.getUUID()))
                sheet.actions.add(disabled("Accept Party", "Every participant must unlock the required advancement."));
            else sheet.actions.add(sheet.button("accept-party:" + offer.key() + ":" + quest.hashCode() + ":" + party.ref()
                            + ":" + party.members().stream().sorted().toList(), "Accept Party",
                    party.members().size() + " members · " + (party.ref().provider().equals("ffa")
                            ? "Fantasy Feudalism Administration" : "FTB Teams"), () -> accept(offer, true)));
        }
        if (offer.contract() != null) {
            var escrow = quest.reward().items().getFirst();
            if (section == Section.REWARDS) {
                var item = QuestInventory.decode(player, escrow.stack());
                sheet.preview = item.copyWithCount(Math.min(escrow.count(), item.getMaxStackSize()));
            }
            var contract = runtime.ledger.state.contracts.get(offer.contract());
            if (contract != null && contract.owner().equals(player.getUUID()))
                sheet.actions.add(sheet.button("withdraw:" + contract.id(), "Withdraw", "Withdraw an unassigned contract and return its escrow.",
                        () -> runtime.ledger.cancelContract(contract.id(), player.getUUID())));
        }
    }

    private void accept(QuestLedger.Offer offer, boolean party) {
        runtime.recover(player);
        var run = runtime.accept(player, board, offer.key(), party);
        for (UUID id : run.members.keySet()) {
            var online = runtime.server.getPlayerList().getPlayer(id);
            if (online != null) QuestRuntime.message(online, "Quest accepted: " + run.quest.title());
        }
        navigate(Page.LOG);
        openDetail();
        runId = run.id;
        section = Section.OBJECTIVES;
    }

    private void renderRun(Sheet sheet, Run run) {
        var quest = run.quest;
        sheet.heading = quest.title();
        sheet.summary = run.party == null ? "Personal Quest" : "Party Quest · " + run.members.size() + " participants";
        if (run.ready()) sheet.summary += " · Ready to turn in";
        if (section == Section.OVERVIEW) {
            var details = new ArrayList<String>();
            if (run.party != null) details.add("Your contribution: " + run.members.get(player.getUUID()).contribution);
            if (run.expires > 0) details.add("Time remaining: " + remaining(run.expires));
            if (run.rotating) details.add("Board refresh in " + remaining(runtime.ledger.board(run.board).nextRotation));
            for (var objective : quest.objectives()) {
                if (objective.area() != null && objective.clue().isBlank()) {
                    var destination = objective.area();
                    details.add("Objective location: " + destination.dimension() + " · " + destination.x() + ", " + destination.y() + ", " + destination.z());
                }
            }
            if (quest.rules().originalBoard() || run.contract != null) {
                var home = QuestRuntime.BoardLocation.parse(run.board);
                var pos = home.position();
                details.add("Return to " + home.dimension() + " · " + pos.getX() + ", " + pos.getY() + ", " + pos.getZ());
            }
            sheet.description = description(quest, details);
        }
        if (section == Section.OBJECTIVES) renderObjectives(sheet, quest, run);
        if (section == Section.REWARDS) renderRewards(sheet, quest, run.party != null);
        if (!logOnly && run.ready() && ((!quest.rules().originalBoard() && run.contract == null) || run.board.equals(board)))
            sheet.actions.add(sheet.button("turn-in:" + run.id, "Turn In Quest", () -> {
                runtime.turnIn(player, run.id, board);
                navigate(Page.INBOX);
            }));
        sheet.actions.add(sheet.button("abandon:" + run.id + ":" + confirmAbandon,
                confirmAbandon ? "Confirm Abandon" : "Abandon Quest", "Removes this quest from your log.", () -> {
                    if (confirmAbandon) {
                        runtime.ledger.abandon(run.id, player.getUUID());
                        closeDetail();
                    } else confirmAbandon = true;
                }));
    }

    private void renderObjectives(Sheet sheet, QuestDefinition quest, Run run) {
        var objectiveIndexes = java.util.stream.IntStream.range(0, quest.objectives().size()).boxed().toList();
        var party = run == null && quest.rules().party() ? runtime.ledger.preferred(player.getUUID()) : null;
        for (int i : sheet.slice(objectiveIndexes)) {
            var objective = quest.objectives().get(i);
            int count = run == null ? 0 : run.progress[i];
            int target = run == null ? objective.requiredAmount(1) : run.targets[i];
            String info = count >= target ? "Complete" : run != null && !run.open(i) ? "Locked" : "";
            if (party != null && validPartySize(quest.rules(), party)) {
                int partyTarget = objective.requiredAmount(party.members().size());
                if (!quest.rules().personal()) target = partyTarget;
                else if (partyTarget != target) info = "· Party ×" + partyTarget;
            }
            Button submit = null;
            if (run != null && run.open(i) && objective.acceptsItems() && !(QuestDefinition.Objective.parcelKind(objective.kind()) && objective.area() == null)) {
                String actionLabel = QuestDefinition.Objective.parcelKind(objective.kind()) ? "Deliver" : "Submit";
                submit = logOnly ? disabled(actionLabel, "Visit the appropriate quest board.")
                        : sheet.button("submit:" + run.id + ":" + i, actionLabel, "Submit the required items from your inventory.",
                                () -> runtime.submit(player, run.id, i, board));
            }
            sheet.rows.add(new Row(objectiveLabel(objective), info, count, target, submit));
        }
    }

    private static boolean validPartySize(QuestDefinition.Rules rules, QuestLedger.Party party) {
        int size = party.members().size();
        return size >= rules.minParty() && size <= rules.maxParty();
    }

    private static String objectiveLabel(QuestDefinition.Objective objective) {
        if (!objective.clue().isBlank()) return objective.clue();
        String target = objective.name();
        if (target.isEmpty() && objective.target() != null) {
            var key = ResourceLocation.parse(objective.target());
            target = (objective.acceptsItems() || objective.kind() == QuestDefinition.Kind.FISH || objective.kind() == QuestDefinition.Kind.BREW || objective.kind() == QuestDefinition.Kind.LOOT_DROP) ? itemName(key)
                    : (objective.kind() == QuestDefinition.Kind.MINE || objective.kind() == QuestDefinition.Kind.HARVEST) ? BuiltInRegistries.BLOCK.get(key).getName().getString()
                    : BuiltInRegistries.ENTITY_TYPE.getOptional(key).map(type -> type.getDescription().getString())
                            .orElse(key.toString());
        }
        String label = switch (objective.kind()) {
            case HUNTING -> "Hunt " + target;
            case EXTERMINATION -> "Exterminate " + target;
            case GATHERING -> "Gather " + target;
            case DELIVERY -> "Deliver " + target;
            case EXPLORATION -> "Find the destination";
            case BOUNTY -> "Defeat " + target;
            case ESCORT -> target.isEmpty() ? "Escort the NPC" : "Escort " + target;
            case DUNGEON -> "Defeat " + target + " in the dungeon";
            case DEFEND -> "Defend against " + target;
            case POPULATION -> "Increase the " + target + " population";
            case MINE -> "Mine " + target;
            case HARVEST -> "Harvest mature " + target;
            case FISH -> "Catch " + target;
            case BREW -> "Brew " + target;
            case HONEY -> "Harvest honey or honeycomb";
            case CURE -> "Cure a zombie villager";
            case TRIAL -> "Complete a trial spawner encounter";
            case VAULT -> "Unlock a trial chamber vault";
            case HEAL -> "Heal another player with a potion";
            case LOOT_DROP -> "Collect dropped " + target;
            case PARCEL, SMUGGLE -> objective.area() == null ? "Carry the sealed parcel to another village" : "Deliver the sealed parcel to the destination board";
        };
        if (objective.condition().equals("armored")) label += " in full armor";
        if (objective.condition().equals("enhanced")) label += " with effects or enchanted gear";
        if (objective.enchantment() != null) label += " (" + objective.enchantment().replace("minecraft:", "") + " " + objective.enchantmentLevel() + "+)";
        if (objective.potion() != null) label += " (" + objective.potion().replace("minecraft:", "") + ")";
        if (objective.dimension() != null) label += " in " + objective.dimension().replace("minecraft:", "").replace('_', ' ');
        if (objective.structure() != null) label += " in " + objective.structure().replace("minecraft:", "").replace('_', ' ');
        return label;
    }

    private static String itemName(ResourceLocation id) {
        var type = BuiltInRegistries.ITEM.get(id);
        return type == Items.AIR ? id.toString() : type.getDescription().getString();
    }

    private void renderRewards(Sheet sheet, QuestDefinition quest, boolean party) {
        if (party) sheet.summary += " · " + quest.rules().distribution().name().toLowerCase(java.util.Locale.ROOT) + " item/XP payout";
        var lines = rewardLines(quest.reward());
        if (party && quest.reward().denar() > 0) {
            int index = lines.indexOf(quest.reward().denar() + " Denar");
            lines.set(index, quest.reward().denar() + " Denar per eligible player");
        }
        for (String reward : sheet.slice(lines)) sheet.rows.add(new Row(reward, "", 0, 0, null));
    }

    private static List<String> rewardLines(QuestDefinition.Reward reward) {
        var lines = new ArrayList<String>();
        reward.items().forEach(item -> lines.add(item.count() + " × " + itemName(ResourceLocation.parse(item.item()))));
        if (reward.experience() > 0) lines.add(reward.experience() + " XP");
        if (reward.denar() > 0) lines.add(reward.denar() + " Denar");
        if (!reward.commands().isEmpty()) lines.add("Additional server rewards");
        if (lines.isEmpty()) lines.add("No material reward");
        return lines;
    }

    private static String description(QuestDefinition quest, List<String> details) {
        String text = switch (quest.description()) {
            case "Bring the smith eight iron ingots. Submit them at the board and then turn in the posting." ->
                    "Bring the smith the requested iron ingots. Submit them at the board and then turn in the posting.";
            case "Put eight skeletons to rest before the board rotates." -> "Put the requested skeletons to rest before the board rotates.";
            case "Deal with twenty zombies before they can reach the town." -> "Deal with the zombies before they can reach the town.";
            default -> quest.description();
        };
        if (details.isEmpty()) return text;
        return (text.isBlank() ? "" : text + "\n\n") + String.join("\n", details);
    }

    private static Button disabled(String label, String help) { return new Button(-1, label, help); }

    private void navigate(Page target) {
        page = target;
        closeDetail();
        index = 0;
    }

    private void openDetail() {
        listIndex = index;
        index = 0;
        section = Section.OVERVIEW;
    }

    private void closeDetail() {
        if (section != Section.LIST) index = listIndex;
        section = Section.LIST;
        posting = null;
        runId = null;
        confirmAbandon = false;
    }

    private static String remaining(long deadline) {
        long seconds = Math.max(0, (deadline - QuestRuntime.now() + 999) / 1000);
        return seconds >= 3600 ? seconds / 3600 + "h " + (seconds % 3600) / 60 + "m"
                : seconds / 60 + "m " + seconds % 60 + "s";
    }

    private final class Sheet {
        final List<Button> tabs = new ArrayList<>();
        final List<Button> sections = new ArrayList<>();
        final List<Row> rows = new ArrayList<>();
        final List<Button> actions = new ArrayList<>();
        final List<Control> controls = new ArrayList<>();
        String heading = "";
        String summary = "";
        String description = "";
        int pages = 1;
        Button back;
        Button previous;
        Button next;
        ItemStack preview = ItemStack.EMPTY;

        Button button(String key, String label, Runnable action) { return button(key, label, "", action); }

        Button button(String key, String label, String help, Runnable action) {
            var button = new Button(controls.size(), label, help);
            controls.add(new Control(key, action));
            return button;
        }

        <T> List<T> slice(List<T> entries) {
            pages = Math.max(1, (entries.size() + PAGE_SIZE - 1) / PAGE_SIZE);
            index = Math.clamp(index, 0, pages - 1);
            if (index > 0) previous = button("previous:" + index, "<", "Previous page", () -> index--);
            if (index + 1 < pages) next = button("next:" + index, ">", "Next page", () -> index++);
            int start = index * PAGE_SIZE;
            return entries.subList(start, Math.min(start + PAGE_SIZE, entries.size()));
        }

        QuestBoardView snapshot() {
            ItemStack icon = view != null && ItemStack.matches(view.preview(), preview) ? view.preview() : preview;
            return new QuestBoardView(containerId, revision, page, section, heading, summary, description, notice,
                    index + 1, pages, List.copyOf(tabs), List.copyOf(sections), List.copyOf(rows), List.copyOf(actions),
                    back, previous, next, icon);
        }
    }
}
