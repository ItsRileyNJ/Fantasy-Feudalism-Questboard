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
        System.out.println("Quest catalog tests passed: 46 quests, reward scaling, Denar fallback, party targets, and rotation persistence.");
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
