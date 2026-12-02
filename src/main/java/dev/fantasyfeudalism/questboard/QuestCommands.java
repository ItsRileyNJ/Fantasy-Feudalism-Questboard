package dev.fantasyfeudalism.questboard;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.io.IOException;
import java.util.function.BiConsumer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

final class QuestCommands {
    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = literal("questboard");
        root.then(literal("log").executes(context -> player(context, (runtime, player) ->
                QuestMenu.open(player, runtime, null, true))));
        root.then(literal("claim").executes(context -> player(context, QuestRuntime::claim)));
        root.then(literal("bind").requires(source -> source.hasPermission(2))
                .then(argument("profile", StringArgumentType.word()).executes(context -> player(context, (runtime, player) -> {
                    String board = targetedBoard(runtime, player);
                    String profile = StringArgumentType.getString(context, "profile");
                    runtime.ledger.bind(board, profile, QuestRuntime.now());
                    QuestRuntime.message(player, "Board profile set to " + profile + ".");
                }))));
        root.then(literal("reload").requires(source -> source.hasPermission(2)).executes(context -> {
            var runtime = QuestBoardMod.runtime(context.getSource().getServer());
            if (runtime == null) {
                context.getSource().sendFailure(Component.literal("Quest Board data is unavailable. Check the server log."));
                return 0;
            }
            try {
                runtime.reload();
                context.getSource().sendSuccess(() -> Component.literal("Quest Board configuration reloaded."), false);
                return 1;
            } catch (IOException | RuntimeException ex) {
                context.getSource().sendFailure(Component.literal("Could not reload quests: " + ex.getMessage()));
                return 0;
            }
        }));
        root.then(literal("reputation").requires(source -> source.hasPermission(2))
                .then(argument("player", EntityArgument.player())
                    .then(argument("value", IntegerArgumentType.integer(0, 100)).executes(context -> {
                        var runtime = QuestBoardMod.runtime(context.getSource().getServer());
                        if (runtime == null) return 0;
                        var target = EntityArgument.getPlayer(context, "player");
                        int value = IntegerArgumentType.getInteger(context, "value");
                        runtime.ledger.writable();
                        runtime.ledger.state.reputation.put(target.getUUID(), value);
                        runtime.ledger.save();
                        context.getSource().sendSuccess(() -> Component.literal("Quest reputation set to " + value + "."), false);
                        return 1;
                    }))));
        var title = argument("title", StringArgumentType.greedyString()).executes(QuestCommands::post);
        var duration = argument("seconds", IntegerArgumentType.integer(60, 604800)).then(title);
        var reward = argument("reward_count", IntegerArgumentType.integer(1, 2304)).then(duration);
        var count = argument("amount", IntegerArgumentType.integer(1, 2304)).then(reward);
        var supply = argument("supply", ResourceLocationArgument.id()).then(count);
        root.then(literal("post").then(supply));
        dispatcher.register(root);
    }

    private static int post(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        return player(context, (runtime, player) -> runtime.post(player, targetedBoard(runtime, player),
                ResourceLocationArgument.getId(context, "supply").toString(),
                IntegerArgumentType.getInteger(context, "amount"),
                IntegerArgumentType.getInteger(context, "reward_count"),
                IntegerArgumentType.getInteger(context, "seconds"),
                StringArgumentType.getString(context, "title")));
    }

    private static int player(CommandContext<CommandSourceStack> context, BiConsumer<QuestRuntime, ServerPlayer> action)
            throws CommandSyntaxException {
        var player = context.getSource().getPlayerOrException();
        var runtime = QuestBoardMod.runtime(context.getSource().getServer());
        if (runtime == null) {
            QuestRuntime.message(player, "Quest Board data is unavailable. Contact an administrator.");
            return 0;
        }
        if (!player.isAlive() || player.isSpectator()) return 0;
        runtime.act(player, () -> action.accept(runtime, player));
        return 1;
    }

    private static String targetedBoard(QuestRuntime runtime, ServerPlayer player) {
        if (!(player.pick(7, 0, false) instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK)
            throw new IllegalArgumentException("Look at a nearby quest board.");
        var level = player.serverLevel();
        BlockPos part = hit.getBlockPos();
        var state = level.getBlockState(part);
        if (!(state.getBlock() instanceof QuestBoardBlock)) throw new IllegalArgumentException("Look at a nearby quest board.");
        BlockPos anchor = QuestBoardBlock.anchor(part, state);
        if (!QuestBoardBlock.isAnchor(level.getBlockState(anchor))) throw new IllegalArgumentException("The board is incomplete.");
        String key = QuestRuntime.location(level, anchor);
        runtime.ledger.addBoard(key);
        return key;
    }
}
