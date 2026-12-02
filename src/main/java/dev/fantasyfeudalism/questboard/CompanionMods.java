package dev.fantasyfeudalism.questboard;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.ModList;
import static dev.fantasyfeudalism.questboard.QuestLedger.Party;
import static dev.fantasyfeudalism.questboard.QuestState.PartyRef;

final class CompanionMods implements QuestLedger.Parties {
    private static final String FTB = "ftbteams";
    private static final String FFA = "ffa";
    private static final String MERCENARIES = "villagerscontract";
    private static final String ADMIN = "dev.fantasyfeudalism.administration.";
    private static final String TEAM_API = "dev.ftb.mods.ftbteams.api.";

    private final MinecraftServer server;
    private FtbAccess ftb;
    private AdministrationAccess administration;
    private SettlementAccess settlements;
    private CurrencyAccess currency;
    private final Set<String> warned = new LinkedHashSet<>();

    CompanionMods(MinecraftServer server) {
        this.server = server;
        if (ModList.get().isLoaded(FTB)) ftb = setup(FTB, FtbAccess::new);
        if (ModList.get().isLoaded(FFA)) {
            administration = setup(FFA, AdministrationAccess::new);
            currency = setup("FFA Denar", CurrencyAccess::new);
        }
        if (ModList.get().isLoaded(MERCENARIES)) settlements = setup(MERCENARIES, SettlementAccess::new);
    }

    private interface Adapter<T> { T get() throws ReflectiveOperationException; }

    private <T> T setup(String provider, Adapter<T> read) {
        try {
            return read.get();
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            if (warned.add(provider)) QuestBoardMod.LOGGER.warn("Quest Board could not access {}.", provider, exception);
            return null;
        }
    }

    @Override
    public Party preferred(UUID player) {
        Party party = ftb == null ? null : setup(FTB, () -> ftb.forPlayer(player));
        if (party != null) return party;
        return administration == null ? null : setup(FFA, () -> administration.forPlayer(player));
    }

    @Override
    public Party current(PartyRef ref) {
        return switch (ref.provider()) {
            case FTB -> ftb == null ? null : setup(FTB, () -> ftb.byId(ref));
            case FFA -> administration == null ? null : setup(FFA, () -> administration.byId(ref));
            default -> null;
        };
    }

    record Settlement(UUID owner, int rank) {}

    Settlement settlement(ServerLevel level, BlockPos pos) {
        return settlements == null || level == null ? null :
                setup(MERCENARIES, () -> settlements.at(level, pos));
    }

    boolean currencyAvailable() { return currency != null && administration != null; }

    void credit(ServerPlayer player, UUID receipt, long amount) {
        if (!currencyAvailable()) throw new IllegalArgumentException("Denar rewards require Fantasy Feudalism Administration.");
        try {
            Object app = administration.app();
            if (app == null) throw new IllegalArgumentException("The Denar wallet is currently unavailable.");
            currency.credit(player, app, receipt, amount);
        } catch (InvocationTargetException exception) {
            if (exception.getCause() instanceof IllegalArgumentException rejected) throw rejected;
            throw new IllegalStateException("The Denar payment could not be confirmed.", exception.getCause());
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("The Denar adapter could not issue this payment.", exception);
        }
    }

    private static final class FtbAccess {
        private final Method api, manager, byPlayer, byId, isParty, id, owner, members;

        FtbAccess() throws ReflectiveOperationException {
            Class<?> apiType = Class.forName(TEAM_API + "FTBTeamsAPI");
            Class<?> managerType = Class.forName(TEAM_API + "TeamManager");
            Class<?> teamType = Class.forName(TEAM_API + "Team");
            api = apiType.getMethod("api");
            manager = api.getReturnType().getMethod("getManager");
            byPlayer = managerType.getMethod("getTeamForPlayerID", UUID.class);
            byId = managerType.getMethod("getTeamByID", UUID.class);
            isParty = teamType.getMethod("isPartyTeam");
            id = teamType.getMethod("getId");
            owner = teamType.getMethod("getOwner");
            members = teamType.getMethod("getMembers");
        }

        Party forPlayer(UUID player) throws ReflectiveOperationException {
            Object teams = manager.invoke(api.invoke(null));
            if (teams == null) return null;
            Object team = ((Optional<?>) byPlayer.invoke(teams, player)).orElse(null);
            if (team == null || !(boolean) isParty.invoke(team)) return null;
            var party = read(new PartyRef(FTB, (UUID) id.invoke(team)), team);
            return party.members().contains(player) ? party : null;
        }

        Party byId(PartyRef ref) throws ReflectiveOperationException {
            Object teams = manager.invoke(api.invoke(null));
            if (teams == null) return null;
            Object team = ((Optional<?>) byId.invoke(teams, ref.id())).orElse(null);
            return team == null || !(boolean) isParty.invoke(team)
                    ? new Party(ref, null, Set.of()) : read(ref, team);
        }

        private Party read(PartyRef ref, Object team) throws ReflectiveOperationException {
            var roster = new LinkedHashSet<UUID>();
            for (Object member : (Set<?>) members.invoke(team)) roster.add((UUID) member);
            return new Party(ref, (UUID) owner.invoke(team), roster);
        }
    }

    private final class AdministrationAccess {
        private final Field instance, serverField, storage, parties, leader, members;
        private final Method state;

        AdministrationAccess() throws ReflectiveOperationException {
            var type = Class.forName(ADMIN + "Administration");
            instance = type.getField("INSTANCE");
            serverField = type.getField("server");
            storage = type.getField("storage");
            state = storage.getType().getMethod("state");
            parties = state.getReturnType().getField("parties");
            var party = Class.forName(ADMIN + "Model$Party");
            leader = party.getField("leader");
            members = party.getField("members");
        }

        Object app() throws IllegalAccessException {
            Object app = instance.get(null);
            return app != null && serverField.get(app) == server ? app : null;
        }

        private Map<?, ?> all() throws ReflectiveOperationException {
            Object app = app();
            if (app == null) return null;
            Object data = storage.get(app);
            return data == null ? null : (Map<?, ?>) parties.get(state.invoke(data));
        }

        Party forPlayer(UUID player) throws ReflectiveOperationException {
            var all = all();
            if (all == null) return null;
            for (var entry : all.entrySet()) {
                if (((Map<?, ?>) members.get(entry.getValue())).containsKey(player.toString()))
                    return read(new PartyRef(FFA, UUID.fromString((String) entry.getKey())), entry.getValue());
            }
            return null;
        }

        Party byId(PartyRef ref) throws ReflectiveOperationException {
            var all = all();
            if (all == null) return null;
            Object party = all.get(ref.id().toString());
            return party == null ? new Party(ref, null, Set.of()) : read(ref, party);
        }

        private Party read(PartyRef ref, Object party) throws IllegalAccessException {
            var roster = new LinkedHashSet<UUID>();
            for (Object id : ((Map<?, ?>) members.get(party)).keySet()) roster.add(UUID.fromString((String) id));
            return new Party(ref, UUID.fromString((String) leader.get(party)), roster);
        }
    }

    private static final class CurrencyAccess {
        private final Field economy;
        private final Method parse, pay;

        CurrencyAccess() throws ReflectiveOperationException {
            var app = Class.forName(ADMIN + "Administration");
            var denar = Class.forName(ADMIN + "QuestDenar");
            economy = app.getField("economy");
            parse = denar.getMethod("parse", java.util.Collection.class, boolean.class);
            pay = economy.getType().getDeclaredMethod("quest", ServerPlayer.class, String.class, long.class, denar);
            if (!pay.trySetAccessible()) throw new IllegalAccessException("FFA's idempotent wallet operation is inaccessible.");
        }

        void credit(ServerPlayer player, Object app, UUID id, long amount) throws ReflectiveOperationException {
            Object operation = parse.invoke(null, java.util.List.of("ffa_denar_reward_" + amount), true);
            Object wallet = economy.get(app);
            if (wallet == null || operation == null) throw new IllegalArgumentException("The Denar wallet is currently unavailable.");
            pay.invoke(wallet, player, "ffb:" + id + ":" + player.getUUID(), 0L, operation);
        }
    }

    private static final class SettlementAccess {
        private final Method get, at;
        private final Field owner, rank;

        SettlementAccess() throws ReflectiveOperationException {
            var villages = Class.forName("dev.villagerscontract.VillageBells");
            get = villages.getMethod("get", ServerLevel.class);
            at = villages.getDeclaredMethod("at", ServerLevel.class, BlockPos.class);
            owner = at.getReturnType().getDeclaredField("owner");
            rank = at.getReturnType().getDeclaredField("rank");
            if (!at.trySetAccessible() || !owner.trySetAccessible() || !rank.trySetAccessible())
                throw new IllegalAccessException("Mercenaries settlement records are inaccessible.");
        }

        Settlement at(ServerLevel level, BlockPos pos) throws ReflectiveOperationException {
            Object entry = at.invoke(get.invoke(null, level), level, pos);
            if (entry == null) return null;
            UUID holder = (UUID) owner.get(entry);
            return holder == null ? null : new Settlement(holder, ((Enum<?>) rank.get(entry)).ordinal());
        }
    }
}
