package dev.fantasyfeudalism.questboard;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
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
            if (quest.sequential() || !quest.prerequisites().isEmpty()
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
        if (!Files.exists(path)) {
            Files.createDirectories(path.getParent());
            try (var example = QuestCatalog.class.getResourceAsStream(EXAMPLE)) {
                if (example == null) throw new IOException("Missing example quest catalog");
                Files.copy(example, path);
            }
        }
        try (var reader = Files.newBufferedReader(path)) {
            var result = JSON.fromJson(reader, QuestCatalog.class);
            if (result == null) throw new IllegalArgumentException("An empty quest catalog is invalid");
            return result;
        }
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
