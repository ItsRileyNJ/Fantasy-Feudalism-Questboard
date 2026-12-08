package dev.fantasyfeudalism.questboard;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

public record QuestDefinition(String id, String title, String description, List<Objective> objectives,
        Reward reward, Rules rules, List<String> prerequisites, boolean sequential, List<String> requiredAdvancements) {
    private static final int MINIMUM_DIFFICULTY = 3;
    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");
    private static final Pattern RESOURCE = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public QuestDefinition(String id, String title, String description, List<Objective> objectives,
            Reward reward, Rules rules, List<String> prerequisites, boolean sequential) {
        this(id, title, description, objectives, reward, rules, prerequisites, sequential, List.of());
    }

    public QuestDefinition {
        checkId(id);
        title = required(title, 80, "title");
        description = bounded(description, 2000, "description");
        objectives = List.copyOf(objectives);
        if (objectives.isEmpty() || objectives.size() > 16) throw new IllegalArgumentException("Expected 1–16 objectives");
        reward = reward == null ? Reward.EMPTY : reward;
        rules = rules == null ? Rules.DEFAULT : rules;
        if (reward.items().size() > 32 || reward.experience() > 1_000_000
                || reward.denar() > 1_000_000_000 || reward.commands().size() > 16) {
            throw new IllegalArgumentException("Configured reward exceeds the quest limits");
        }
        prerequisites = prerequisites == null ? List.of() : List.copyOf(prerequisites);
        prerequisites.forEach(QuestDefinition::checkId);
        requiredAdvancements = requiredAdvancements == null ? List.of() : List.copyOf(requiredAdvancements);
        range(requiredAdvancements.size(), 0, 32, "required advancements");
        requiredAdvancements.forEach(QuestDefinition::resource);
        if (prerequisites.contains(id)) throw new IllegalArgumentException("Quest cannot require itself");
    }

    public enum Kind { HUNTING, EXTERMINATION, GATHERING, DELIVERY, EXPLORATION, BOUNTY, ESCORT, DUNGEON, DEFEND, POPULATION, MINE, HARVEST, FISH, BREW, HONEY, CURE, TRIAL, VAULT, HEAL, LOOT_DROP, PARCEL, SMUGGLE }
    public enum Availability { PERMANENT, ONE_TIME, RECURRING, LIMITED }
    public enum Distribution { INDIVIDUAL, SHARED, CONTRIBUTION, LEADER }

    public record Area(String dimension, int x, int y, int z, int radius) {
        public Area {
            resource(dimension);
            range(radius, 1, 128, "area radius");
        }

        public boolean contains(String world, double px, double py, double pz) {
            double dx = px - (x + 0.5), dy = py - (y + 0.5), dz = pz - (z + 0.5);
            return dimension.equals(world) && dx * dx + dy * dy + dz * dz <= radius * radius;
        }
    }

    public record Objective(Kind kind, String target, int amount, String name, Area area, UUID entity, String clue, String dimension, String structure, String enchantment, int enchantmentLevel, String potion, String condition, boolean unique, int maxAmount, List<String> variants) {
        public Objective(Kind kind, String target, int amount, String name, Area area, UUID entity, String clue) {
            this(kind, target, amount, name, area, entity, clue, null, null, null, 0, null, null, false, 0, List.of());
        }
        public Objective {
            if (kind == null) throw new IllegalArgumentException("Objective kind is required");
            if (kind == Kind.EXPLORATION || kind == Kind.ESCORT || parcelKind(kind) || unique) amount = 1;
            if (maxAmount == 0) maxAmount = amount;
            range(maxAmount, amount, 1_000_000, "maximum objective amount");
            variants = variants == null ? List.of() : List.copyOf(variants);
            variants.forEach(QuestDefinition::resource);
            if (dimension != null) resource(dimension);
            if (structure != null) resource(structure);
            if (enchantment != null) { resource(enchantment); range(enchantmentLevel, 1, 255, "enchantment level"); }
            if (potion != null) resource(potion);
            condition = condition == null ? "" : condition;
            if (!List.of("", "enhanced", "armored").contains(condition)) throw new IllegalArgumentException("Unknown kill condition " + condition);
            range(amount, 1, 1_000_000, "objective amount");
            name = bounded(name, 80, "entity name");
            clue = bounded(clue, 500, "clue");
            if (kind != Kind.EXPLORATION && kind != Kind.ESCORT && !parcelKind(kind)) resource(target);
            switch (kind) {
                case EXTERMINATION, DELIVERY, EXPLORATION, ESCORT, DUNGEON, DEFEND, POPULATION -> {
                    if (area == null) throw new IllegalArgumentException(kind + " requires an area");
                }
                case BOUNTY -> {
                    if (entity == null && name.isBlank()) throw new IllegalArgumentException("Bounty requires a name or entity UUID");
                }
                default -> { }
            }
            if (kind == Kind.ESCORT && entity == null) throw new IllegalArgumentException("Escort requires an NPC UUID");
        }

        int requiredAmount(int partySize) {
            // Named single bounties, NPCs and locations represent unique completions.
            boolean single = unique || switch (kind) {
                case EXPLORATION, ESCORT, PARCEL, SMUGGLE -> true;
                case BOUNTY -> entity != null || amount == 1;
                case HUNTING, EXTERMINATION, DUNGEON, DEFEND -> entity != null;
                default -> false;
            };
            return single ? 1 : Math.multiplyExact(Math.multiplyExact(amount, MINIMUM_DIFFICULTY), partySize);
        }

        String requirementKey() {
            return switch (kind) {
                case GATHERING, DELIVERY -> "item:" + target;
                case HUNTING, EXTERMINATION, BOUNTY, DUNGEON, DEFEND -> "kill:" + target;
                case POPULATION -> "population:" + target;
                case ESCORT -> "escort:" + entity;
                case MINE, HARVEST -> "block:" + target;
                case FISH, BREW, HONEY, LOOT_DROP -> "item:" + target;
                case CURE, TRIAL, VAULT, HEAL -> kind.name() + ":" + target;
                case PARCEL, SMUGGLE -> "parcel:" + (area == null ? "village" : area.dimension() + ":" + area.x() + ":" + area.y() + ":" + area.z());
                case EXPLORATION -> "location:" + area.dimension() + ":" + area.x() + ":" + area.y() + ":" + area.z();
            };
        }

        boolean acceptsItems() {
            return kind == Kind.GATHERING || kind == Kind.DELIVERY || parcelKind(kind);
        }

        static boolean parcelKind(Kind kind) { return kind == Kind.PARCEL || kind == Kind.SMUGGLE; }

        Objective roll(java.util.Random random) {
            String selected = variants.isEmpty() ? target : variants.get(random.nextInt(variants.size()));
            int count = amount + random.nextInt(maxAmount - amount + 1);
            return new Objective(kind, selected, count, name, area, entity, clue, dimension, structure, enchantment,
                    enchantmentLevel, potion, condition, unique, count, List.of());
        }

        boolean matchesKill(String type, String customName, UUID victim) {
            return switch (kind) {
                case HUNTING, EXTERMINATION, BOUNTY, DUNGEON, DEFEND ->
                        target.equals(type) && (name.isEmpty() || name.equals(customName))
                                && (entity == null || entity.equals(victim));
                default -> false;
            };
        }
    }

    public record ItemAmount(String item, int count, String stack) {
        public ItemAmount {
            resource(item);
            range(count, 1, 8192, "item count");
            if (stack != null && stack.length() > 65536) throw new IllegalArgumentException("Encoded item is too large");
        }
    }

    public record Reward(List<ItemAmount> items, int experience, long denar, List<String> commands) {
        public static final Reward EMPTY = new Reward(List.of(), 0, 0, List.of());

        public Reward {
            items = items == null ? List.of() : List.copyOf(items);
            commands = commands == null ? List.of() : List.copyOf(commands);
            range(items.size(), 0, 2048, "reward item entries");
            range(experience, 0, 64_000_000, "experience");
            if (denar < 0 || denar > 64_000_000_000L) throw new IllegalArgumentException("Denar is out of range");
            range(commands.size(), 0, 1024, "reward commands");
            commands.forEach(command -> required(command, 500, "reward command"));
        }

        boolean empty() { return items.isEmpty() && experience == 0 && denar == 0 && commands.isEmpty(); }
    }

    public record Rules(Boolean personal, Boolean party, int minParty, int maxParty,
            boolean scaleRewards, int minContribution, int radius, boolean lateJoin,
            Availability availability, Distribution distribution, long cooldownSeconds, long timeLimitSeconds,
            int maxAccepted, int completionLimit, boolean originalBoard, int reputation, int settlementRank) {
        public static final Rules DEFAULT = new Rules(true, true, 1, 32, false, 0, 0, false,
                Availability.PERMANENT, Distribution.INDIVIDUAL, 0, 0, 0, 0, false, 0, 0);

        public Rules {
            personal = personal == null || personal;
            party = party == null || party;
            if (!personal && !party) throw new IllegalArgumentException("At least one acceptance mode is required");
            minParty = minParty == 0 ? 1 : minParty;
            maxParty = maxParty == 0 ? 32 : maxParty;
            range(minParty, 1, 64, "minimum party size");
            range(maxParty, minParty, 64, "maximum party size");
            range(radius, 0, 128, "participation radius");
            range(minContribution, 0, 1_000_000, "minimum contribution");
            range(maxAccepted, 0, 100_000, "acceptance limit");
            range(completionLimit, 0, 100_000, "completion limit");
            range(reputation, 0, 100, "reputation");
            range(settlementRank, 0, 8, "settlement rank");
            availability = availability == null ? Availability.PERMANENT : availability;
            distribution = distribution == null ? Distribution.INDIVIDUAL : distribution;
            if (availability == Availability.LIMITED && completionLimit == 0)
                throw new IllegalArgumentException("Limited quests require a completion limit");
            if (availability == Availability.RECURRING && cooldownSeconds == 0)
                throw new IllegalArgumentException("Recurring quests require a cooldown");
            if (cooldownSeconds < 0 || timeLimitSeconds < 0 || cooldownSeconds > 31536000 || timeLimitSeconds > 31536000)
                throw new IllegalArgumentException("Quest time settings must be between zero and one year");
        }
    }

    static void checkId(String id) {
        if (id == null || !ID.matcher(id).matches()) throw new IllegalArgumentException("Invalid quest or board ID: " + id);
    }

    static void resource(String id) {
        if (id == null || !RESOURCE.matcher(id).matches()) throw new IllegalArgumentException("Invalid registry ID: " + id);
    }

    static void range(int number, int min, int max, String name) {
        if (number < min || number > max) throw new IllegalArgumentException(name + " must be between " + min + " and " + max);
    }

    static String required(String s, int max, String name) {
        s = bounded(s, max, name);
        if (s.isBlank()) throw new IllegalArgumentException(name + " is required");
        return s;
    }

    static String bounded(String s, int max, String name) {
        if (s == null) return "";
        if (s.length() > max) throw new IllegalArgumentException(name + " exceeds " + max + " characters");
        return s;
    }
}
