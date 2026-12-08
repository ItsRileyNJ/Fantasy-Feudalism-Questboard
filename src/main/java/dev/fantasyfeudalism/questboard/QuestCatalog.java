package dev.fantasyfeudalism.questboard;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

record QuestCatalog(boolean settlements, Map<String, BoardConfig> boards, List<QuestDefinition> quests,
        List<QuestDefinition> templates) {
    static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    static final String EXAMPLE = "/quest-board.example.json";
    static final String BUILTINS = "/quest-board.builtin.json";
    static final String LOCATIONS = "/quest-board.locations.example.json";

    QuestCatalog {
        boards = boards == null ? Map.of() : Map.copyOf(boards);
        quests = quests == null ? List.of() : List.copyOf(quests);
        templates = templates == null ? List.of() : List.copyOf(templates);
        var all = new LinkedHashMap<String, QuestDefinition>();
        for (var quest : quests) {
            if (all.putIfAbsent(quest.id(), quest) != null) throw new IllegalArgumentException("Duplicate quest " + quest.id());
        }
        for (var quest : templates) {
            if (all.putIfAbsent(quest.id(), quest) != null) throw new IllegalArgumentException("Duplicate quest " + quest.id());
            if (!quest.prerequisites().isEmpty()
                    || quest.objectives().stream().anyMatch(o -> !o.clue().isBlank()
                        || o.kind() == QuestDefinition.Kind.ESCORT || o.entity() != null)) {
                throw new IllegalArgumentException("Template " + quest.id() + " requires a handcrafted quest");
            }
        }
        var verified = new HashSet<String>();
        for (var quest : quests) validateChain(quest, all, new HashSet<>(), verified);
        var questIds = ids(quests);
        var templateIds = ids(templates);
        boards.forEach((id, configuration) -> {
            QuestDefinition.checkId(id);
            if (!questIds.containsAll(configuration.pinned()) || !templateIds.containsAll(configuration.templates()))
                throw new IllegalArgumentException("Unknown quest or template on board " + id);
        });
    }

    private static Set<String> ids(List<QuestDefinition> definitions) {
        var ids = new HashSet<String>();
        definitions.forEach(quest -> ids.add(quest.id()));
        return ids;
    }

    private static void validateChain(QuestDefinition quest, Map<String, QuestDefinition> all,
            Set<String> path, Set<String> verified) {
        if (verified.contains(quest.id())) return;
        if (!path.add(quest.id())) throw new IllegalArgumentException("Circular prerequisite at " + quest.id());
        for (String id : quest.prerequisites()) {
            var prerequisite = all.get(id);
            if (prerequisite == null) throw new IllegalArgumentException("Unknown prerequisite " + id);
            validateChain(prerequisite, all, path, verified);
        }
        path.remove(quest.id());
        verified.add(quest.id());
    }

    static QuestCatalog read(Path path) throws IOException {
        return read(path, false);
    }

    static QuestCatalog read(Path path, boolean denarAvailable) throws IOException {
        if (!Files.exists(path)) {
            Files.createDirectories(path.getParent());
            try (var example = QuestCatalog.class.getResourceAsStream(EXAMPLE)) {
                if (example == null) throw new IOException("Missing example quest catalog");
                Files.copy(example, path);
            }
        }
        Path locationExamples = path.resolveSibling("quest-board.locations.example.json");
        if (!Files.exists(locationExamples)) {
            try (var example = QuestCatalog.class.getResourceAsStream(LOCATIONS)) {
                if (example != null) Files.copy(example, locationExamples);
            }
        }
        try (var reader = Files.newBufferedReader(path)) {
            var raw = JsonParser.parseReader(reader);
            if (!raw.isJsonObject()) throw new IllegalArgumentException("An empty quest catalog is invalid");
            var data = raw.getAsJsonObject();
            if (!data.has("includeBuiltInQuests") || data.get("includeBuiltInQuests").getAsBoolean())
                mergeBuiltins(data);
            applyRewards(data, denarAvailable);
            return JSON.fromJson(data, QuestCatalog.class);
        }
    }

    // Extend old default profiles without rewriting or replacing administrator-authored files.
    private static void mergeBuiltins(JsonObject data) throws IOException {
        try (var resource = QuestCatalog.class.getResourceAsStream(BUILTINS)) {
            if (resource == null) throw new IOException("Missing built-in quest catalog");
            JsonArray bundled = JsonParser.parseReader(new InputStreamReader(resource, StandardCharsets.UTF_8)).getAsJsonArray();
            JsonArray templates = array(data, "templates");
            Set<String> ids = new HashSet<>();
            for (var quest : templates) ids.add(quest.getAsJsonObject().get("id").getAsString());
            Set<String> pinned = new HashSet<>();
            for (var quest : array(data, "quests")) pinned.add(quest.getAsJsonObject().get("id").getAsString());
            JsonObject boards = data.getAsJsonObject("boards");
            JsonObject defaultBoard = boards == null ? null : boards.getAsJsonObject("default");
            JsonArray pool = defaultBoard == null ? new JsonArray() : array(defaultBoard, "templates");
            Set<String> existing = new HashSet<>();
            for (var entry : pool) existing.add(entry.getAsString());
            for (var entry : bundled) {
                String id = entry.getAsJsonObject().get("id").getAsString();
                if (pinned.contains(id)) continue; // Explicit handcrafted override.
                if (ids.add(id)) templates.add(entry);
                if (existing.add(id)) pool.add(id);
            }
        }
    }

    private static void applyRewards(JsonObject data, boolean denarAvailable) {
        int multiplier = data.has("rewardMultiplier") ? data.get("rewardMultiplier").getAsInt() : 4;
        int denarPerEmerald = data.has("denarPerEmerald") ? data.get("denarPerEmerald").getAsInt() : 10;
        QuestDefinition.range(multiplier, 1, 16, "reward multiplier");
        QuestDefinition.range(denarPerEmerald, 0, 10000, "Denar per emerald");
        for (String key : List.of("quests", "templates")) {
            for (var entry : array(data, key)) {
                JsonObject quest = entry.getAsJsonObject();
                if (!quest.has("reward") || quest.get("reward").isJsonNull()) continue;
                JsonObject reward = quest.getAsJsonObject("reward");
                long emeralds = 0;
                JsonArray items = array(reward, "items");
                for (var item : items) {
                    var obj = item.getAsJsonObject();
                    int original = obj.get("count").getAsInt();
                    if ("minecraft:emerald".equals(obj.get("item").getAsString())) emeralds += original;
                    obj.addProperty("count", Math.multiplyExact(original, multiplier));
                }
                if (reward.has("experience"))
                    reward.addProperty("experience", Math.toIntExact(reducedReward(reward.get("experience").getAsLong(), multiplier)));
                long denar = reward.has("denar") ? reward.get("denar").getAsLong() : denarAvailable ? Math.multiplyExact(emeralds, denarPerEmerald) : 0;
                // Apply the additional 20% reduction to the already-balanced Denar reward.
                reward.addProperty("denar", Math.multiplyExact(reducedReward(denar, multiplier), 4L) / 5L);
            }
        }
    }

    private static long reducedReward(long base, int multiplier) {
        if (base < 0) throw new IllegalArgumentException("Reward cannot be negative");
        return Math.multiplyExact(Math.multiplyExact(base, multiplier), 3L) / 4L;
    }

    private static JsonArray array(JsonObject object, String key) {
        if (!object.has(key) || object.get(key).isJsonNull()) object.add(key, new JsonArray());
        return object.getAsJsonArray(key);
    }


    QuestDefinition quest(String id) {
        return quests.stream().filter(quest -> quest.id().equals(id)).findFirst().orElse(null);
    }

    QuestDefinition template(String id) {
        return templates.stream().filter(quest -> quest.id().equals(id)).findFirst().orElse(null);
    }

    BoardConfig board(String profile) {
        return boards.getOrDefault(profile, BoardConfig.EMPTY);
    }

    record BoardConfig(List<String> pinned, List<String> templates, long rotationSeconds, int templateCount) {
        static final BoardConfig EMPTY = new BoardConfig(List.of(), List.of(), 0, 0);

        BoardConfig {
            pinned = pinned == null ? List.of() : List.copyOf(pinned);
            templates = templates == null ? List.of() : List.copyOf(templates);
            if (new HashSet<>(pinned).size() != pinned.size() || new HashSet<>(templates).size() != templates.size())
                throw new IllegalArgumentException("Board lists contain duplicate IDs");
            if (rotationSeconds < 0 || rotationSeconds > 31536000)
                throw new IllegalArgumentException("Invalid board rotation interval");
            QuestDefinition.range(templateCount, 0, templates.size(), "template count");
            if (templateCount > 0 && rotationSeconds == 0)
                throw new IllegalArgumentException("A board with templates requires a rotation interval");
        }
    }
}
