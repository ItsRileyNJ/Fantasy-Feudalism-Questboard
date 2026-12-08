package dev.fantasyfeudalism.questboard;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import static dev.fantasyfeudalism.questboard.QuestDefinition.Kind;

/** Server-only bridge for vanilla actions that have no reliable NeoForge completion event. */
public final class QuestActivityHooks {
    public static void broken(ServerPlayer player, BlockPos pos, net.minecraft.world.level.block.state.BlockState state, boolean silkTouch) {
        var runtime = QuestBoardMod.runtime(player.serverLevel().getServer());
        if (runtime != null) runtime.blockBroken(player, pos, state, silkTouch);
    }

    public static void credit(ServerPlayer player, Kind kind, String target, ServerLevel level, BlockPos pos, int count, String receipt) {
        var runtime = QuestBoardMod.runtime(level.getServer());
        if (runtime != null) runtime.eventProgress(player, kind, target, level, pos, count, receipt);
    }
}
