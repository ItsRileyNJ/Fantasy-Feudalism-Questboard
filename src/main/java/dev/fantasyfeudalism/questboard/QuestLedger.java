package dev.fantasyfeudalism.questboard;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import static dev.fantasyfeudalism.questboard.QuestDefinition.*;
import static dev.fantasyfeudalism.questboard.QuestState.*;

final class QuestLedger {
    static final String FAILURE_MESSAGE = "Quest failed and removed from quest log.";
    static final int MAX_ACTIVE_PER_PLAYER = 64;
    static final int CONTRACTS_PER_BOARD = 27;

    interface Parties {
        Party preferred(UUID player);
        Party current(PartyRef ref);
    }

    interface Eligibility {
        int reputation(UUID player, String board);
        int rank(String board);
        default boolean availableQuest(String board, QuestDefinition quest) { return true; }
        default boolean hasAdvancement(UUID player, String advancement) { return false; }
    }

    // A null lookup means the provider is unavailable. An empty party means it confirmed disbanding.
    record Party(PartyRef ref, UUID leader, Set<UUID> members) {
        Party { members = Set.copyOf(members); }
    }

    record Offer(String key, QuestDefinition quest, boolean rotating, UUID contract) {}

    final QuestState state;
    QuestCatalog catalog;
    private final Path path;
    private final Parties parties;
    private final Eligibility eligibility;
    private IOException failure;

    QuestLedger(Path path, QuestCatalog catalog, Parties parties, Eligibility eligibility) throws IOException {
        this.path = path;
        this.catalog = catalog;
        this.parties = parties;
        this.eligibility = eligibility;
        state = QuestState.read(path);
    }

    void writable() {
        if (failure != null) throw new IllegalStateException("Quest data could not be saved. Contact an administrator.", failure);
    }

    void save() {
        writable();
        try {
            state.write(path);
        } catch (IOException exception) {
            failure = exception;
            throw new IllegalStateException("Quest data could not be saved. Contact an administrator.", exception);
        }
    }

    void addBoard(String key) {
        if (!state.boards.containsKey(key)) {
            writable();
            state.boards.put(key, new Board());
            save();
        }
    }

    void bind(String key, String profile, long now) {
        writable();
        Board board = board(key);
        if (!catalog.boards().containsKey(profile)) throw new IllegalArgumentException("Unknown board profile.");
        if (!board.profile.equals(profile)) {
            board.profile = profile;
            board.nextRotation = 0;
            rotate(key, board, now);
            save();
        }
    }

    void removeBoard(String key) {
        writable();
        if (state.boards.remove(key) == null) return;
        failRuns(run -> run.board.equals(key));
        state.contracts.values().stream().filter(contract -> contract.board().equals(key)).toList()
                .forEach(this::refundContract);
        save();
    }

    Board board(String key) {
        Board board = state.boards.get(key);
        if (board == null) throw new IllegalArgumentException("This board is no longer available.");
        return board;
    }

    void tick(long now) {
        writable();
        boolean changed = false;
        for (var entry : state.boards.entrySet()) {
            var board = entry.getValue();
            if (board.nextRotation > 0 && now >= board.nextRotation || board.nextRotation == 0
                    && catalog.board(board.profile).templateCount() > 0) {
                rotate(entry.getKey(), board, now);
                changed = true;
            }
        }
        changed |= failRuns(run -> run.expires > 0 && now >= run.expires);
        for (var contract : List.copyOf(state.contracts.values())) {
            if (now >= contract.expires()) {
                failRuns(run -> contract.id().equals(run.contract));
                refundContract(contract);
                changed = true;
            }
        }
        var snapshots = new java.util.HashMap<PartyRef, Party>();
        for (var run : List.copyOf(state.runs.values())) {
            if (run.party == null) continue;
            if (!snapshots.containsKey(run.party)) snapshots.put(run.party, parties.current(run.party));
            changed |= reconcile(run, snapshots.get(run.party));
        }
        if (changed) save();
    }

    private void rotate(String key, Board board, long now) {
        failRuns(run -> run.board.equals(key) && run.rotating);
        board.posted.clear();
        board.generation++;
        var options = catalog.board(board.profile);
        board.rotationSeconds = options.rotationSeconds();
        board.nextRotation = options.templateCount() == 0 ? 0 : now + board.rotationSeconds * 1000;
        String previous = "r:" + board.id + ":" + (board.generation - 1) + ":";
        state.completed.keySet().removeIf(keyOfOffer -> keyOfOffer.startsWith(previous));
        if (options.templateCount() == 0) return;
        var pool = new ArrayList<>(options.templates());
        Collections.shuffle(pool);
        int rank = eligibility.rank(key);
        var requirements = new HashSet<String>();
        for (var offer : fixedOffers(key, board, rank)) reserve(offer.quest(), requirements);
        for (String id : pool) {
            var quest = catalog.template(id);
            if (!eligibility.availableQuest(key, quest)) continue;
            quest = new QuestDefinition(quest.id(), quest.title(), quest.description(), quest.objectives().stream().map(o -> o.roll(java.util.concurrent.ThreadLocalRandom.current())).toList(), quest.reward(), quest.rules(), quest.prerequisites(), quest.sequential(), quest.requiredAdvancements());
            if (quest.rules().settlementRank() > rank || !reserve(quest, requirements)) continue;
            board.posted.put(id, quest);
            if (board.posted.size() == options.templateCount()) break;
        }
    }

    // Reserve all objectives together. A failed reservation must leave the set intact.
    private static boolean reserve(QuestDefinition quest, Set<String> requirements) {
        var requested = quest.objectives().stream().map(Objective::requirementKey).toList();
        if (requested.stream().anyMatch(requirements::contains)) return false;
        requirements.addAll(requested);
        return true;
    }

    private boolean available(Offer offer) {
        return offer.quest().rules().availability() != Availability.LIMITED
                || state.completed.getOrDefault(offer.key(), 0) < offer.quest().rules().completionLimit();
    }

    private List<Offer> fixedOffers(String key, Board board, int rank) {
        var result = new ArrayList<Offer>();
        // Funded contracts are already backed by inventory and have priority over overlapping pinned quests.
        for (var contract : state.contracts.values()) {
            if (contract.board().equals(key)) result.add(new Offer("c:" + contract.id(), contract.quest(), false, contract.id()));
        }
        for (String id : catalog.board(board.profile).pinned()) {
            var quest = catalog.quest(id);
            if (quest.rules().settlementRank() <= rank && eligibility.availableQuest(key, quest)) {
                var offer = new Offer("p:" + board.id + ":" + id, quest, false, null);
                if (available(offer)) result.add(offer);
            }
        }
        return result;
    }

    List<Offer> offers(String key) {
        var board = board(key);
        var result = new ArrayList<Offer>();
        var requirements = new HashSet<String>();
        int rank = eligibility.rank(key);
        for (var offer : fixedOffers(key, board, rank)) {
            if (reserve(offer.quest(), requirements)) result.add(offer);
        }
        // Apply the same rule to saved rotations, including worlds upgraded from earlier versions.
        board.posted.forEach((id, quest) -> {
            var offer = new Offer("r:" + board.id + ":" + board.generation + ":" + id, quest, true, null);
            if (quest.rules().settlementRank() <= rank && eligibility.availableQuest(key, quest) && available(offer) && reserve(quest, requirements)) result.add(offer);
        });
        return result;
    }

    List<Offer> offers(String board, UUID player) {
        return offers(board).stream().filter(offer -> advancementEligible(player, offer.quest())).toList();
    }

    boolean advancementEligible(UUID player, QuestDefinition quest) {
        return BossAdvancementGate.permits(quest, advancement -> eligibility.hasAdvancement(player, advancement));
    }

    boolean partyAdvancementEligible(Offer offer, Party party, UUID player) {
        // An existing run enrolls only the requesting late joiner, not the current full party roster.
        boolean existing = state.runs.values().stream().anyMatch(run -> run.offer.equals(offer.key()) && party.ref().equals(run.party));
        return existing ? advancementEligible(player, offer.quest())
                : party.members().stream().allMatch(id -> advancementEligible(id, offer.quest()));
    }

    boolean uniqueContract(String board, QuestDefinition quest) {
        var requirements = new HashSet<String>();
        for (var offer : offers(board)) offer.quest().objectives().forEach(o -> requirements.add(o.requirementKey()));
        // A previously hidden funded contract still reserves its objective.
        for (var contract : state.contracts.values()) {
            if (contract.board().equals(board))
                contract.quest().objectives().forEach(o -> requirements.add(o.requirementKey()));
        }
        return reserve(quest, requirements);
    }

    boolean failRuns(Predicate<Run> criterion) {
        var doomed = state.runs.values().stream().filter(criterion).toList();
        for (var run : doomed) {
            run.members.keySet().forEach(member -> state.failures.merge(member, 1, Integer::sum));
            run.deposits.forEach(this::parcelItems);
            if (run.parcelReward != null) state.parcels.remove(run.parcelReward);
            state.runs.remove(run.id);
        }
        return !doomed.isEmpty();
    }

    private boolean reconcile(Run run, Party party) {
        if (party == null) return false;
        if (party.members().isEmpty()) return failRuns(candidate -> candidate == run);
        var former = run.members.keySet().stream().filter(id -> !party.members().contains(id)).toList();
        for (var id : former) {
            run.members.remove(id);
            state.failures.merge(id, 1, Integer::sum);
        }
        if (run.members.isEmpty()) failRuns(candidate -> candidate == run);
        return !former.isEmpty();
    }

    boolean participating(Run run, UUID player) {
        if (!run.members.containsKey(player)) return false;
        if (run.party == null) return true;
        Party party = parties.current(run.party);
        return party != null && party.members().contains(player);
    }

    List<Run> active(UUID player) {
        return state.runs.values().stream().filter(run -> participating(run, player)).toList();
    }

    Party preferred(UUID player) { return parties.preferred(player); }

    private boolean eligible(UUID player, String board, QuestDefinition quest, long now) {
        if (!advancementEligible(player, quest)) return false;
        var history = state.history.getOrDefault(player, Map.of());
        var rules = quest.rules();
        if (!history.keySet().containsAll(quest.prerequisites())) return false;
        Long last = history.get(quest.id());
        if (last != null && (rules.availability() == Availability.ONE_TIME
                || now - last < rules.cooldownSeconds() * 1000)) return false;
        return eligibility.reputation(player, board) >= rules.reputation();
    }

    private boolean hasActive(UUID player, String quest) {
        return state.runs.values().stream().anyMatch(run -> run.quest.id().equals(quest) && participating(run, player));
    }

    private void capacity(Offer offer, int incoming) {
        int reserved = state.runs.values().stream().filter(run -> run.offer.equals(offer.key()))
                .mapToInt(run -> run.members.size()).sum();
        Rules rules = offer.quest().rules();
        if (rules.maxAccepted() != 0 && reserved + incoming > rules.maxAccepted())
            throw new IllegalArgumentException("No acceptance slots remain for that quest.");
        if (rules.availability() == Availability.LIMITED
                && state.completed.getOrDefault(offer.key(), 0) + reserved + incoming > rules.completionLimit())
            throw new IllegalArgumentException("Not enough completion slots remain for that quest.");
        if (offer.contract() != null && reserved != 0)
            throw new IllegalArgumentException("That contract is already assigned.");
    }

    Run accept(String board, String desired, UUID player, boolean group, long now) {
        tick(now);
        var offer = offers(board).stream().filter(candidate -> candidate.key().equals(desired)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("That posting is no longer available."));
        var quest = offer.quest();
        var rules = quest.rules();
        if (group && !rules.party() || !group && !rules.personal())
            throw new IllegalArgumentException("This quest does not support that mode.");
        if (!advancementEligible(player, quest)) throw new IllegalArgumentException("You have not unlocked the required advancement.");
        if (!eligible(player, board, quest, now)) throw new IllegalArgumentException("You do not meet this quest's requirements.");
        if (offer.contract() != null && player.equals(state.contracts.get(offer.contract()).owner()))
            throw new IllegalArgumentException("The contract owner cannot accept their own contract.");
        Party party = group ? parties.preferred(player) : null;
        if (group && party == null) throw new IllegalArgumentException("Join a party to accept this quest together.");
        if (party != null) {
            var existing = state.runs.values().stream().filter(run -> run.offer.equals(offer.key()) && party.ref().equals(run.party))
                    .findFirst().orElse(null);
            if (existing != null) {
                if (participating(existing, player)) return existing;
                if (!rules.lateJoin() || existing.ready() || existing.members.size() >= rules.maxParty()
                        || hasActive(player, quest.id()) || active(player).size() >= MAX_ACTIVE_PER_PLAYER)
                    throw new IllegalArgumentException("This party quest is closed to new participants.");
                if (offer.contract() != null) throw new IllegalArgumentException("Funded contracts use their original roster.");
                capacity(offer, 1);
                var member = new Member();
                member.late = true;
                existing.members.put(player, member);
                save();
                return existing;
            }
        }
        List<UUID> roster = party == null ? List.of(player) : party.members().stream().sorted().toList();
        if (party != null && (roster.size() < rules.minParty() || roster.size() > rules.maxParty()))
            throw new IllegalArgumentException("The party does not meet this quest's size requirements.");
        for (UUID id : roster) {
            if (!advancementEligible(id, quest)) throw new IllegalArgumentException("Every party member must unlock the required advancement.");
            if (offer.contract() != null && id.equals(state.contracts.get(offer.contract()).owner())
                    || !eligible(id, board, quest, now) || hasActive(id, quest.id())
                    || active(id).size() >= MAX_ACTIVE_PER_PLAYER)
                throw new IllegalArgumentException("A participant already has this quest or does not meet its requirements.");
        }
        capacity(offer, roster.size());
        var run = new Run();
        run.board = board;
        run.offer = offer.key();
        run.quest = quest;
        run.rotating = offer.rotating();
        run.contract = offer.contract();
        run.party = party == null ? null : party.ref();
        run.expires = rules.timeLimitSeconds() == 0 ? 0 : now + rules.timeLimitSeconds() * 1000;
        run.startSize = roster.size();
        run.targets = quest.objectives().stream().mapToInt(objective -> objective.requiredAmount(roster.size())).toArray();
        run.progress = new int[run.targets.length];
        run.population = new int[run.targets.length];
        Arrays.fill(run.population, -1);
        roster.forEach(id -> run.members.put(id, new Member()));
        state.runs.put(run.id, run);
        save();
        return run;
    }

    boolean progress(Run run, int objective, UUID player, int credit) {
        if (credit <= 0 || !run.open(objective) || !participating(run, player)) return false;
        int count = Math.min(run.targets[objective] - run.progress[objective], credit);
        run.progress[objective] += count;
        run.members.get(player).contribution += count;
        return true;
    }

    void abandon(UUID id, UUID player) {
        writable();
        var run = requireRun(id, player);
        run.members.remove(player);
        if (run.members.isEmpty()) {
            if (run.parcelReward != null) state.parcels.remove(run.parcelReward);
            state.runs.remove(id);
        }
        save();
    }

    Run requireRun(UUID id, UUID player) {
        Run run = state.runs.get(id);
        if (run == null || !participating(run, player)) throw new IllegalArgumentException("That quest is no longer active for you.");
        return run;
    }

    List<UUID> turnIn(UUID id, String board, UUID player, long now) {
        tick(now);
        var run = requireRun(id, player);
        if (!run.ready()) throw new IllegalArgumentException("Complete all objectives before turning in the quest.");
        if ((run.quest.rules().originalBoard() || run.contract != null) && !run.board.equals(board))
            throw new IllegalArgumentException("Return this quest to its original board.");
        var rules = run.quest.rules();
        Party party = run.party == null ? null : parties.current(run.party);
        if (run.party != null && (party == null || !party.members().contains(player)))
            throw new IllegalArgumentException("Party membership could not be confirmed.");
        var participants = run.members.keySet().stream()
                .filter(member -> party == null || party.members().contains(member)).sorted().toList();
        var eligible = participants.stream().filter(member -> {
            var info = run.members.get(member);
            return run.party == null || info.contribution >= Math.max(info.late ? 1 : 0, rules.minContribution());
        }).toList();
        // Denar is a fixed personal award, independent of the other payout distribution.
        var currencyRecipients = eligible;
        if (run.party != null && rules.distribution() == Distribution.LEADER) {
            eligible = eligible.contains(party.leader()) ? List.of(party.leader()) : List.of();
        }
        if (run.party != null && rules.distribution() == Distribution.CONTRIBUTION)
            eligible = eligible.stream().filter(member -> run.members.get(member).contribution > 0).toList();
        var payments = payouts(run, eligible);
        for (UUID recipient : currencyRecipients) {
            var other = payments.getOrDefault(recipient, Reward.EMPTY);
            payments.put(recipient, new Reward(other.items(), other.experience(), run.quest.reward().denar(), other.commands()));
        }
        payments.forEach((recipient, reward) -> parcel(recipient, reward));
        if (run.contract != null) {
            UUID owner = state.contracts.get(run.contract).owner();
            run.deposits.values().forEach(items -> parcelItems(owner, items));
        }
        for (UUID member : participants) {
            var info = run.members.get(member);
            if (info.late && info.contribution < Math.max(1, rules.minContribution())) continue;
            state.history.computeIfAbsent(member, ignored -> new java.util.LinkedHashMap<>())
                    .put(run.quest.id(), now);
            state.reputation.merge(member, 1, (previous, one) -> Math.min(100, previous + one));
        }
        if (rules.availability() == Availability.LIMITED)
            state.completed.merge(run.offer, participants.size(), Integer::sum);
        if (run.contract != null) state.contracts.remove(run.contract);
        state.runs.remove(id);
        save();
        return participants;
    }

    private Map<UUID, Reward> payouts(Run run, List<UUID> eligible) {
        var payments = new java.util.LinkedHashMap<UUID, Reward>();
        if (eligible.isEmpty()) return payments;
        var reward = run.quest.reward();
        var rules = run.quest.rules();
        int multiplier = rules.scaleRewards() ? run.startSize : 1;
        var distribution = run.party == null ? Distribution.INDIVIDUAL : rules.distribution();
        long[] weights = eligible.stream().mapToLong(id ->
                distribution == Distribution.CONTRIBUTION ? run.members.get(id).contribution : 1).toArray();
        for (int i = 0; i < eligible.size(); i++) {
            var items = new ArrayList<ItemAmount>();
            for (var item : reward.items()) {
                long remaining = portion((long) item.count() * multiplier, weights, distribution, i);
                while (remaining > 0) {
                    int count = (int) Math.min(8192, remaining);
                    items.add(new ItemAmount(item.item(), count, item.stack()));
                    remaining -= count;
                }
            }
            int xp = (int) portion((long) reward.experience() * multiplier, weights, distribution, i);
            var commands = new ArrayList<String>();
            // Each listed command is one indivisible reward unit.
            for (var command : reward.commands()) {
                long count = portion(multiplier, weights, distribution, i);
                for (int repetition = 0; repetition < count; repetition++) commands.add(command);
            }
            payments.put(eligible.get(i), new Reward(items, xp, 0, commands));
        }
        return payments;
    }

    static long portion(long amount, long[] weights, Distribution distribution, int index) {
        if (distribution == Distribution.INDIVIDUAL || distribution == Distribution.LEADER) return amount;
        var total = java.math.BigInteger.valueOf(Arrays.stream(weights).sum());
        var whole = java.math.BigInteger.valueOf(amount);
        long[] portions = new long[weights.length];
        var remainders = new java.math.BigInteger[weights.length];
        long reserved = 0;
        for (int i = 0; i < weights.length; i++) {
            var values = whole.multiply(java.math.BigInteger.valueOf(weights[i])).divideAndRemainder(total);
            portions[i] = values[0].longValueExact();
            remainders[i] = values[1];
            reserved += portions[i];
        }
        var ranking = java.util.stream.IntStream.range(0, weights.length).boxed()
                .sorted(Comparator.comparing((Integer i) -> remainders[i]).reversed()).toList();
        for (int i = 0; i < amount - reserved; i++) portions[ranking.get(i)]++;
        return portions[index];
    }

    UUID parcel(UUID recipient, Reward reward) {
        if (reward.empty()) return null;
        UUID id = UUID.randomUUID();
        state.parcels.put(id, new Parcel(id, recipient, reward));
        return id;
    }

    private void parcelItems(UUID recipient, List<ItemAmount> items) {
        for (int i = 0; i < items.size(); i += 32)
            parcel(recipient, new Reward(items.subList(i, Math.min(i + 32, items.size())), 0, 0, List.of()));
    }

    private void refundContract(Contract contract) {
        parcel(contract.owner(), contract.quest().reward());
        state.contracts.remove(contract.id());
    }

    void cancelContract(UUID id, UUID owner) {
        writable();
        var contract = state.contracts.get(id);
        if (contract == null || !owner.equals(contract.owner())) throw new IllegalArgumentException("That contract is not yours.");
        if (state.runs.values().stream().anyMatch(run -> id.equals(run.contract)))
            throw new IllegalArgumentException("An accepted contract cannot be withdrawn.");
        refundContract(contract);
        save();
    }
}
