package dev.fantasyfeudalism.questboard;

import java.util.List;
import java.util.function.Predicate;

/** Requirements are based on the actual rolled target, including saved postings and custom contracts. */
final class BossAdvancementGate {
    private BossAdvancementGate() {}

    static String encounterAdvancement(String target) {
        if (target == null) return null;
        return switch (target) {
            case "minecraft:warden" -> "ffb:bosses/encounter_warden";
            case "minecraft:wither" -> "ffb:bosses/encounter_wither";
            case "minecraft:ender_dragon" -> "ffb:bosses/encounter_dragon";
            case "minecraft:elder_guardian" -> "ffb:bosses/encounter_elder_guardian";
            default -> target.endsWith(":leviathan") ? "ffb:bosses/encounter_leviathan" : null;
        };
    }

    static List<String> alternatives(String target) {
        String encounter = encounterAdvancement(target);
        if (encounter == null) return List.of();
        return switch (target) {
            case "minecraft:wither" -> List.of(encounter, "minecraft:nether/summon_wither");
            case "minecraft:ender_dragon" -> List.of(encounter, "minecraft:adventure/spyglass_at_dragon", "minecraft:end/kill_dragon");
            default -> List.of(encounter);
        };
    }

    static boolean permits(QuestDefinition quest, Predicate<String> unlocked) {
        if (!quest.requiredAdvancements().stream().allMatch(unlocked)) return false;
        for (var objective : quest.objectives()) {
            boolean kill = switch (objective.kind()) {
                case HUNTING, EXTERMINATION, BOUNTY, DUNGEON, DEFEND -> true;
                default -> false;
            };
            if (!kill) continue;
            var alternatives = alternatives(objective.target());
            if (!alternatives.isEmpty() && alternatives.stream().noneMatch(unlocked)) return false;
        }
        return true;
    }
}
