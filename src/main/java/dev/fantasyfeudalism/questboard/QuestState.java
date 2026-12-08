package dev.fantasyfeudalism.questboard;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import static dev.fantasyfeudalism.questboard.QuestDefinition.*;

final class QuestState {
    int version = 1;
    Map<String, Board> boards = new LinkedHashMap<>();
    Map<UUID, Run> runs = new LinkedHashMap<>();
    Map<UUID, Map<String, Long>> history = new LinkedHashMap<>();
    Map<String, Integer> completed = new LinkedHashMap<>();
    Map<UUID, Integer> reputation = new LinkedHashMap<>();
    Map<UUID, Integer> failures = new LinkedHashMap<>();
    Map<UUID, Parcel> parcels = new LinkedHashMap<>();
    Map<UUID, Transfer> transfers = new LinkedHashMap<>();
    Map<UUID, Contract> contracts = new LinkedHashMap<>();

    static final class Board {
        UUID id = UUID.randomUUID();
        String profile = "default";
        long rotationSeconds;
        long nextRotation;
        int generation;
        Map<String, QuestDefinition> posted = new LinkedHashMap<>();
    }

    static final class Run {
        UUID id = UUID.randomUUID();
        String board;
        String offer;
        QuestDefinition quest;
        PartyRef party;
        boolean rotating;
        UUID contract;
        long expires;
        int startSize;
        int[] targets;
        int[] progress;
        int[] population;
        String originVillage;
        String parcelVillage;
        UUID parcelOwner;
        UUID parcelReward;
        Map<Integer, java.util.Set<String>> credited = new LinkedHashMap<>();
        Map<UUID, Member> members = new LinkedHashMap<>();
        Map<UUID, java.util.List<ItemAmount>> deposits = new LinkedHashMap<>();

        boolean ready() {
            for (int i = 0; i < targets.length; i++) if (progress[i] < targets[i]) return false;
            return true;
        }

        boolean open(int index) {
            if (progress[index] >= targets[index]) return false;
            if (!quest.sequential()) return true;
            for (int i = 0; i < index; i++) if (progress[i] < targets[i]) return false;
            return true;
        }
    }

    static final class Member {
        long contribution;
        boolean late;
    }

    record PartyRef(String provider, UUID id) {}
    record Contract(UUID id, String board, UUID owner, long expires, QuestDefinition quest) {}
    record Parcel(UUID id, UUID recipient, Reward reward) {}
    enum TransferKind { SUBMISSION, FUNDING, PARCEL }
    record SlotChange(int slot, String before, String after) {}
    record Transfer(UUID id, UUID player, TransferKind kind, java.util.List<SlotChange> slots,
            UUID run, int objective, java.util.List<ItemAmount> deposited, Contract contract,
            UUID parcel, Reward remainder, int experience) {}

    static QuestState read(Path path) throws IOException {
        if (!Files.exists(path)) return new QuestState();
        try (var reader = Files.newBufferedReader(path)) {
            var state = QuestCatalog.JSON.fromJson(reader, QuestState.class);
            if (state == null || state.version != 1) throw new IOException("Unsupported or empty world quest state");
            return state;
        }
    }

    void write(Path path) throws IOException {
        byte[] bytes = QuestCatalog.JSON.toJson(this).getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(path.getParent());
        Path temporary = path.resolveSibling(path.getFileName() + ".tmp");
        try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING)) {
            var buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
        Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
}
