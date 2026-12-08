package dev.fantasyfeudalism.questboard;

import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class QuestCatalogTest {
    public static void main(String[] args) throws Exception {
        var directory = Files.createTempDirectory("quest-catalog-test");
        var config = directory.resolve("quest-board.json");
        var standalone = QuestCatalog.read(config, false);
        var withAdministration = QuestCatalog.read(config, true);
        var locations = QuestCatalog.read(directory.resolve("quest-board.locations.example.json"), true);
        var ids = new HashSet<String>();
        for (var quest : standalone.templates()) {
            if (Set.of("bone_bounty", "supply_coal", "field_rations", "town_guard").contains(quest.id())) continue;
            ids.add(quest.id());
            check(quest.reward().experience() > 0, "Default XP missing");
            check(withAdministration.template(quest.id()).reward().denar() > 0, "Default Denar missing");
            check(quest.reward().denar() == 0, "Standalone game must not receive unsupported currency");
            for (var target : quest.objectives()) {
                var rolled = target.roll(new java.util.Random(42));
                check(rolled.amount() >= target.amount() && rolled.amount() <= target.maxAmount(), "Invalid variation");
                if (!target.variants().isEmpty()) check(target.variants().contains(rolled.target()), "Invalid target variation");
            }
        }
        locations.quests().forEach(quest -> ids.add(quest.id()));
        check(ids.size() == 46, "Expected all 46 approved quests but found " + ids.size());
        check(standalone.board("default").templates().containsAll(standalone.templates().stream().map(QuestDefinition::id).toList()), "Default rotation excludes new quests");
        check(standalone.template("pest_control").reward().items().getFirst().count() == 32, "Expected 4x item reward");
        check(standalone.template("pest_control").reward().experience() == 128, "Expected 4x XP reward");
        check(withAdministration.template("pest_control").reward().denar() == 320, "Expected 320 Denar");
        check(standalone.template("unseen_horror").objectives().getFirst().requiredAmount(8) == 1, "Boss must count once per party");
        check(standalone.template("pest_control").objectives().getFirst().requiredAmount(4) == 60, "Countable party scaling");
        check(standalone.template("royal_courier").objectives().getFirst().requiredAmount(8) == 1, "One physical parcel per party");
        check(standalone.template("royal_courier").objectives().getFirst().area() == null, "Standalone village fallback");
        check(locations.quest("royal_courier").objectives().getFirst().area() != null, "Administrator destination example");
        check(standalone.template("hells_fortress").objectives().getFirst().structure().equals("minecraft:fortress"), "Fortress restriction");
        check(standalone.template("withered_kingdom").sequential(), "Multi-stage progression");
        check(standalone.template("enchanters_request").objectives().getFirst().enchantmentLevel() == 2, "Enchantment requirement");
        QuestLedger.Parties parties = new QuestLedger.Parties() {
            public QuestLedger.Party preferred(UUID player) { return null; }
            public QuestLedger.Party current(QuestState.PartyRef party) { return null; }
        };
        QuestLedger.Eligibility eligibility = new QuestLedger.Eligibility() {
            public int reputation(UUID player, String board) { return 100; }
            public int rank(String board) { return 8; }
        };
        var expanded = new QuestCatalog(false, java.util.Map.of("default", new QuestCatalog.BoardConfig(
                List.of(), standalone.templates().stream().map(QuestDefinition::id).toList(), 60, standalone.templates().size())),
                List.of(), standalone.templates());
        var ledger = new QuestLedger(directory.resolve("world.json"), expanded, parties, eligibility);
        ledger.addBoard("board");
        ledger.tick(1);
        var keys = new HashSet<String>();
        for (var offer : ledger.offers("board")) {
            var own = new HashSet<String>();
            for (var objective : offer.quest().objectives()) own.add(objective.requirementKey());
            for (var key : own) check(keys.add(key), "Overlap across rotating postings: " + key);
        }
        var persisted = new QuestLedger(directory.resolve("world.json"), expanded, parties, eligibility);
        check(ledger.offers("board").equals(persisted.offers("board")), "Rolled objectives changed after restart");
        advancementGates(directory, standalone);
        System.out.println("Quest catalog tests passed: 46 quests, reward scaling, Denar fallback, party targets, rotation persistence, and advancement unlocks.");
    }
    private static void advancementGates(java.nio.file.Path directory, QuestCatalog standalone) throws Exception {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var unlocked = new java.util.HashMap<UUID, Set<String>>();
        unlocked.put(a, new HashSet<>());
        unlocked.put(b, new HashSet<>());
        var partyRef = new QuestState.PartyRef("fixture", UUID.randomUUID());
        var party = new QuestLedger.Party(partyRef, a, Set.of(a, b));
        QuestLedger.Parties parties = new QuestLedger.Parties() {
            public QuestLedger.Party preferred(UUID player) { return party; }
            public QuestLedger.Party current(QuestState.PartyRef ref) { return party; }
        };
        QuestLedger.Eligibility eligibility = new QuestLedger.Eligibility() {
            public int reputation(UUID player, String board) { return 100; }
            public int rank(String board) { return 8; }
            public boolean hasAdvancement(UUID player, String advancement) {
                return unlocked.getOrDefault(player, Set.of()).contains(advancement);
            }
        };
        var warden = standalone.template("unseen_horror");
        var wither = standalone.template("withered_kingdom");
        var normal = standalone.template("pest_control");
        var quests = List.of(warden, wither, normal);
        var catalog = new QuestCatalog(false, java.util.Map.of("default", new QuestCatalog.BoardConfig(
                List.of(), quests.stream().map(QuestDefinition::id).toList(), 60, quests.size())), List.of(), quests);
        var path = directory.resolve("advancements.json");
        var ledger = new QuestLedger(path, catalog, parties, eligibility);
        ledger.addBoard("gated");
        ledger.tick(1);
        check(ledger.offers("gated").size() == 3, "Gated quests must remain in the shared rotation");
        check(ledger.offers("gated", a).size() == 1, "Locked boss postings leaked to a player");
        String wardenOffer = ledger.offers("gated").stream().filter(o -> o.quest().id().equals(warden.id())).findFirst().orElseThrow().key();
        try {
            ledger.accept("gated", wardenOffer, a, false, 1);
            throw new AssertionError("Locked boss personal acceptance succeeded");
        } catch (IllegalArgumentException expected) { }
        unlocked.get(a).add("ffb:bosses/encounter_warden");
        check(ledger.offers("gated", a).size() == 2, "Warden encounter did not unlock quest");
        check(ledger.offers("gated", b).size() == 1, "Another player's encounter unlocked quest");
        try {
            ledger.accept("gated", wardenOffer, a, true, 1);
            throw new AssertionError("Party bypassed locked member");
        } catch (IllegalArgumentException expected) { }
        unlocked.get(b).add("ffb:bosses/encounter_warden");
        var run = ledger.accept("gated", wardenOffer, a, true, 1);
        check(run.targets[0] == 1 && run.members.size() == 2, "Unlocked party quest was not accepted normally");
        unlocked.get(a).add("minecraft:nether/summon_wither");
        check(ledger.offers("gated", a).size() == 3, "Withering Heights did not unlock Wither quest");
        check(!ledger.advancementEligible(b, wither), "Wither quest unlocked for wrong participant");
        var dragon = standalone.template("legendary_hunt");
        var leviathan = new QuestDefinition(dragon.id(), dragon.title(), dragon.description(),
                List.of(new QuestDefinition.Objective(QuestDefinition.Kind.HUNTING, "fantasy_feudalism_mobs:leviathan", 1, "", null, null, "")),
                dragon.reward(), dragon.rules(), dragon.prerequisites(), dragon.sequential());
        unlocked.get(a).add("minecraft:end/kill_dragon");
        check(ledger.advancementEligible(a, dragon) && !ledger.advancementEligible(a, leviathan),
                "Dragon advancement incorrectly unlocked Leviathan quest");
        unlocked.get(a).add("ffb:bosses/encounter_leviathan");
        check(ledger.advancementEligible(a, leviathan), "Leviathan advancement did not unlock its posting");
        var custom = new QuestDefinition("custom_gate", "Custom", "", normal.objectives(), normal.reward(),
                normal.rules(), List.of(), false, List.of("minecraft:story/mine_diamond"));
        check(!ledger.advancementEligible(a, custom), "Custom advancement gate was ignored");
        unlocked.get(a).add("minecraft:story/mine_diamond");
        check(ledger.advancementEligible(a, custom), "Custom advancement gate did not unlock");
        var restored = new QuestLedger(path, catalog, parties, eligibility);
        check(restored.offers("gated", b).size() == 2, "Gating was lost when a saved rotation was loaded");
        check(restored.state.runs.containsKey(run.id), "An existing accepted party run was removed");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
