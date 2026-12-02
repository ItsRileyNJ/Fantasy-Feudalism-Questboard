package dev.fantasyfeudalism.questboard;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.phys.Vec3;
import static dev.fantasyfeudalism.questboard.QuestState.*;

final class QuestMenu extends ChestMenu {
    private static final int PAGE_SIZE = 36;
    private final SimpleContainer display;
    private final ServerPlayer player;
    private final QuestRuntime runtime;
    private final BlockPos anchor;
    private final String board;
    private final boolean logOnly;
    private final Runnable[] actions = new Runnable[54];
    private boolean log;
    private boolean confirmAbandon;
    private int page;
    private int descriptionPage;
    private int rewardPage;
    private String selectedPosting;
    private UUID selectedRun;
    private int lastRefresh = -1;

    static void open(ServerPlayer player, QuestRuntime runtime, BlockPos anchor, boolean logOnly) {
        player.openMenu(new SimpleMenuProvider((id, inventory, owner) ->
                new QuestMenu(id, inventory, new SimpleContainer(54), player, runtime, anchor, logOnly),
                Component.literal(logOnly ? "Quest Log" : "Quest Board")));
    }

    static QuestMenu client(int id, Inventory inventory) {
        return new QuestMenu(id, inventory, new SimpleContainer(54), null, null, null, false);
    }

    private QuestMenu(int id, Inventory inventory, SimpleContainer display, ServerPlayer player,
            QuestRuntime runtime, BlockPos anchor, boolean logOnly) {
        super(QuestBoardMod.MENU.get(), id, inventory, display, 6);
        this.display = display;
        this.player = player;
        this.runtime = runtime;
        this.anchor = anchor;
        board = anchor == null ? null : QuestRuntime.location(player.serverLevel(), anchor);
        this.logOnly = logOnly;
        log = logOnly;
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
    public void clicked(int slot, int button, ClickType type, Player viewer) {
        if (runtime == null || type != ClickType.PICKUP || button != 0 || slot < 0 || slot >= actions.length || !stillValid(viewer)) return;
        var action = actions[slot];
        if (action != null) {
            runtime.act(player, action);
            rebuild();
            super.broadcastChanges();
        }
    }

    @Override
    public ItemStack quickMoveStack(Player viewer, int slot) { return ItemStack.EMPTY; }

    @Override
    public void broadcastChanges() {
        int tick = runtime == null ? -1 : runtime.server.getTickCount();
        if (tick != lastRefresh && tick % 10 == 0 && stillValid(player)) {
            lastRefresh = tick;
            rebuild();
        }
        super.broadcastChanges();
    }

    private void rebuild() {
        var fresh = new ItemStack[54];
        java.util.Arrays.fill(fresh, ItemStack.EMPTY);
        java.util.Arrays.fill(actions, null);
        button(fresh, 45, Items.ARROW, "Back", List.of(), () -> {
            if (selectedPosting != null || selectedRun != null) clearSelection();
            else page = Math.max(0, page - 1);
        });
        if (!logOnly) {
            button(fresh, 47, Items.PAPER, "Available Quests", List.of(), () -> navigate(false));
            button(fresh, 48, Items.WRITABLE_BOOK, "Quest Log", List.of(), () -> navigate(true));
        }
        button(fresh, 50, Items.CHEST, "Claim Rewards", List.of(runtime.hasRewards(player.getUUID())
                ? "You have pending rewards." : "No pending rewards."), () -> runtime.claim(player));
        if (selectedRun != null) {
            renderRun(fresh);
        } else if (selectedPosting != null) {
            renderPosting(fresh);
        } else {
            renderList(fresh);
        }
        for (int i = 0; i < fresh.length; i++)
            if (!ItemStack.matches(display.getItem(i), fresh[i])) display.setItem(i, fresh[i]);
    }

    private void renderList(ItemStack[] fresh) {
        if (log) {
            var active = runtime.ledger.active(player.getUUID());
            int first = pageStart(active.size());
            for (int i = first; i < Math.min(first + PAGE_SIZE, active.size()); i++) {
                var run = active.get(i);
                button(fresh, i - first, run.ready() ? Items.ENCHANTED_BOOK : Items.BOOK, run.quest.title(),
                        List.of(run.party == null ? "Personal Quest" : "Party Quest",
                                run.ready() ? "Ready to turn in" : "In progress"), () -> selectedRun = run.id);
            }
            if (active.isEmpty()) label(fresh, 13, Items.BOOK, "No active quests", List.of());
            next(fresh, active.size());
        } else if (board != null && runtime.ledger.state.boards.containsKey(board)) {
            var postings = runtime.ledger.offers(board);
            long rotation = runtime.ledger.board(board).nextRotation;
            if (rotation > 0) label(fresh, 49, Items.CLOCK, "Board Rotation", List.of(remaining(rotation)));
            int first = pageStart(postings.size());
            for (int i = first; i < Math.min(first + PAGE_SIZE, postings.size()); i++) {
                var offer = postings.get(i);
                String label = offer.rotating() ? "Rotating job" : offer.contract() != null ? "Funded contract" : "Pinned quest";
                button(fresh, i - first, Items.PAPER, offer.quest().title(), List.of(label), () -> selectedPosting = offer.key());
            }
            if (postings.isEmpty()) label(fresh, 13, Items.PAPER, "No available quests", List.of());
            next(fresh, postings.size());
        }
    }

    private int pageStart(int size) {
        page = Math.clamp(page, 0, Math.max(0, (size - 1) / PAGE_SIZE));
        return page * PAGE_SIZE;
    }

    private void next(ItemStack[] fresh, int size) {
        if ((page + 1) * PAGE_SIZE < size)
            button(fresh, 53, Items.ARROW, "Next Page", List.of(), () -> page++);
    }

    private void renderPosting(ItemStack[] fresh) {
        var offer = runtime.ledger.offers(board).stream().filter(o -> o.key().equals(selectedPosting)).findFirst().orElse(null);
        if (offer == null) {
            clearSelection();
            renderList(fresh);
            return;
        }
        var quest = offer.quest();
        var rules = quest.rules();
        var facts = wrap(quest.description());
        if (offer.rotating()) facts.add("Expires at board rotation.");
        if (rules.originalBoard()) facts.add("Return to this board.");
        if (rules.reputation() > 0) facts.add("Required reputation: " + rules.reputation());
        if (rules.settlementRank() > 0) facts.add("Required settlement rank: " + rules.settlementRank());
        if (!quest.prerequisites().isEmpty()) facts.add("Prerequisites: " + String.join(", ", quest.prerequisites()));
        if (rules.timeLimitSeconds() > 0) facts.add("Time limit: " + rules.timeLimitSeconds() + "s");
        description(fresh, quest.title(), facts);
        for (int i = 0; i < quest.objectives().size(); i++) {
            var objective = quest.objectives().get(i);
            label(fresh, 9 + i, Items.PAPER, "Objective " + (i + 1), wrap(objective.label() + " ×" + objective.amount()));
        }
        var reward = rewardLines(quest.reward());
        if (rules.party()) reward.add("Party distribution: " + rules.distribution());
        rewards(fresh, reward);
        if (rules.personal()) button(fresh, 38, Items.GREEN_WOOL, "Accept Personal Quest", List.of(), () -> accept(offer, false));
        if (rules.party()) {
            var party = runtime.ledger.preferred(player.getUUID());
            if (party == null) label(fresh, 42, Items.GRAY_WOOL, "Party Quest", List.of("Join a party first."));
            else button(fresh, 42, Items.CYAN_WOOL, "Accept Party Quest",
                    List.of("Members: " + party.members().size(), "Provider: " + (party.ref().provider().equals("ffa")
                            ? "Fantasy Feudalism Administration" : "FTB Teams")), () -> accept(offer, true));
        }
        if (offer.contract() != null) {
            var escrow = quest.reward().items().getFirst();
            var preview = QuestInventory.decode(player, escrow.stack());
            if (!preview.isEmpty()) fresh[33] = preview.copyWithCount(Math.min(escrow.count(), preview.getMaxStackSize()));
            var contract = runtime.ledger.state.contracts.get(offer.contract());
            if (contract != null && contract.owner().equals(player.getUUID()))
                button(fresh, 44, Items.BARRIER, "Withdraw Unassigned Contract",
                        List.of("Returns the escrow to your rewards."), () -> runtime.ledger.cancelContract(contract.id(), player.getUUID()));
        }
    }

    private void accept(QuestLedger.Offer offer, boolean party) {
        runtime.recover(player);
        var run = runtime.ledger.accept(board, offer.key(), player.getUUID(), party, QuestRuntime.now());
        for (UUID member : run.members.keySet()) {
            var online = runtime.server.getPlayerList().getPlayer(member);
            if (online != null) QuestRuntime.message(online, "Quest accepted: " + run.quest.title());
        }
        navigate(true);
        selectedRun = run.id;
    }

    private void renderRun(ItemStack[] fresh) {
        var run = runtime.ledger.state.runs.get(selectedRun);
        if (run == null || !runtime.ledger.participating(run, player.getUUID())) {
            clearSelection();
            renderList(fresh);
            return;
        }
        var facts = wrap(run.quest.description());
        facts.add(run.party == null ? "Personal Quest" : "Party Quest · " + run.members.size() + " participants");
        if (run.party != null) facts.add("Your contribution: " + run.members.get(player.getUUID()).contribution);
        if (run.expires > 0) facts.add("Time remaining: " + remaining(run.expires));
        if (run.rotating) facts.add("Board rotation: " + remaining(runtime.ledger.board(run.board).nextRotation));
        if (run.quest.rules().originalBoard() || run.contract != null) {
            var home = QuestRuntime.BoardLocation.parse(run.board);
            var position = home.position();
            facts.add("Return to " + home.dimension() + " · " + position.getX() + ", " + position.getY() + ", " + position.getZ());
        }
        description(fresh, run.quest.title(), facts);
        for (int i = 0; i < run.targets.length; i++) {
            int index = i;
            var objective = run.quest.objectives().get(i);
            var lore = wrap(objective.label());
            lore.add(run.progress[i] + " / " + run.targets[i]);
            if (!logOnly && run.open(i) && objective.acceptsItems()) {
                lore.add("Click to submit supplies from your inventory.");
                button(fresh, 9 + i, Items.HOPPER, "Submit Supplies", lore, () -> runtime.submit(player, run.id, index, board));
            } else label(fresh, 9 + i, run.progress[i] >= run.targets[i] ? Items.LIME_DYE : Items.PAPER, "Objective " + (i + 1), lore);
        }
        rewards(fresh, rewardLines(run.quest.reward()));
        if (!logOnly && run.ready() && ((!run.quest.rules().originalBoard() && run.contract == null) || run.board.equals(board)))
            button(fresh, 40, Items.EMERALD, "Turn In Quest", List.of(), () -> {
                runtime.turnIn(player, run.id, board);
                clearSelection();
            });
        button(fresh, 44, Items.BARRIER, confirmAbandon ? "Confirm Abandonment" : "Abandon Quest",
                List.of("Removes this quest from your log."), () -> {
                    if (confirmAbandon) {
                        runtime.ledger.abandon(run.id, player.getUUID());
                        clearSelection();
                    } else confirmAbandon = true;
                });
    }

    private void navigate(boolean log) {
        this.log = log;
        page = 0;
        clearSelection();
    }

    private void clearSelection() {
        selectedPosting = null;
        selectedRun = null;
        confirmAbandon = false;
        descriptionPage = 0;
        rewardPage = 0;
    }

    private void description(ItemStack[] fresh, String title, List<String> lines) {
        pagedLabel(fresh, 4, Items.WRITABLE_BOOK, title, lines, descriptionPage, page -> descriptionPage = page);
    }

    private void rewards(ItemStack[] fresh, List<String> lines) {
        pagedLabel(fresh, 31, Items.GOLD_INGOT, "Rewards", lines, rewardPage, page -> rewardPage = page);
    }

    private void pagedLabel(ItemStack[] fresh, int slot, Item item, String title, List<String> lines,
            int requested, java.util.function.IntConsumer select) {
        int pageSize = 14;
        int last = Math.max(0, (lines.size() - 1) / pageSize);
        int page = Math.min(requested, last);
        int first = page * pageSize;
        var visible = new ArrayList<>(lines.subList(first, Math.min(first + pageSize, lines.size())));
        if (last > 0) visible.add("Page " + (page + 1) + " of " + (last + 1));
        label(fresh, slot, item, title, visible);
        if (page > 0) button(fresh, slot - 1, Items.ARROW, "Previous Page", List.of(), () -> select.accept(page - 1));
        if (page < last) button(fresh, slot + 1, Items.ARROW, "Next Page", List.of(), () -> select.accept(page + 1));
    }

    private static ArrayList<String> rewardLines(QuestDefinition.Reward reward) {
        var lines = new ArrayList<String>();
        reward.items().forEach(item -> lines.add(item.count() + " × " + item.item()));
        if (reward.experience() > 0) lines.add(reward.experience() + " XP");
        if (reward.denar() > 0) lines.add(reward.denar() + " Denar");
        if (!reward.commands().isEmpty()) lines.add("Additional server rewards");
        if (lines.isEmpty()) lines.add("No material reward");
        return lines;
    }

    private static String remaining(long deadline) {
        long seconds = Math.max(0, (deadline - QuestRuntime.now() + 999) / 1000);
        return seconds >= 3600 ? seconds / 3600 + "h " + (seconds % 3600) / 60 + "m"
                : seconds / 60 + "m " + seconds % 60 + "s";
    }

    private static ArrayList<String> wrap(String value) {
        var result = new ArrayList<String>();
        var line = new StringBuilder();
        for (String word : value.split("\\s+")) {
            if (word.isBlank()) continue;
            if (line.length() > 0 && line.length() + word.length() > 62) {
                result.add(line.toString());
                line.setLength(0);
            }
            if (line.length() > 0) line.append(' ');
            line.append(word);
        }
        if (line.length() > 0) result.add(line.toString());
        return result;
    }

    private void button(ItemStack[] fresh, int slot, Item item, String name, List<String> body, Runnable action) {
        label(fresh, slot, item, name, body);
        actions[slot] = action;
    }

    private void label(ItemStack[] fresh, int slot, Item item, String name, List<String> body) {
        var stack = new ItemStack(item);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(name).withStyle(style -> style.withItalic(false)));
        List<Component> lines = body.stream().limit(28).<Component>map(s -> Component.literal(s)
                .withStyle(style -> style.withItalic(false).withColor(ChatFormatting.GRAY))).toList();
        stack.set(DataComponents.LORE, new ItemLore(lines));
        fresh[slot] = stack;
    }
}
