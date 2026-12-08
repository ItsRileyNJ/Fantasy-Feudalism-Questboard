package dev.fantasyfeudalism.questboard;

import dev.fantasyfeudalism.questboard.mixin.PlayerDataStorageQuestAccessor;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import static dev.fantasyfeudalism.questboard.QuestDefinition.*;
import static dev.fantasyfeudalism.questboard.QuestState.*;

final class QuestInventory {
    private static final String RECEIPT = "ffb_inventory_transaction";
    private static final int MAIN_SLOTS = 36;

    record Debit(List<SlotChange> slots, List<ItemAmount> items) {}
    record Credit(List<SlotChange> slots, List<ItemAmount> remaining) {}

    static Debit take(ServerPlayer player, Predicate<ItemStack> matches, int maximum) {
        var changes = new ArrayList<SlotChange>();
        var removed = new ArrayList<ItemAmount>();
        int remaining = maximum;
        for (int slot = 0; slot < MAIN_SLOTS && remaining > 0; slot++) {
            var stack = player.getInventory().getItem(slot);
            if (stack.isEmpty() || !matches.test(stack)) continue;
            int count = Math.min(stack.getCount(), remaining);
            changes.add(new SlotChange(slot, encode(player, stack),
                    encode(player, stack.copyWithCount(stack.getCount() - count))));
            removed.add(new ItemAmount(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                    count, encode(player, stack.copyWithCount(1))));
            remaining -= count;
        }
        return new Debit(changes, removed);
    }

    static Credit give(ServerPlayer player, List<ItemAmount> items) {
        var planned = new ItemStack[MAIN_SLOTS];
        for (int i = 0; i < MAIN_SLOTS; i++) planned[i] = player.getInventory().getItem(i).copy();
        var remainingItems = new ArrayList<ItemAmount>();
        for (var item : items) {
            var stack = rewardStack(player, item);
            if (stack.isEmpty()) {
                remainingItems.add(item);
                continue;
            }
            int remaining = item.count();
            for (int pass = 0; pass < 2 && remaining > 0; pass++) {
                for (int slot = 0; slot < MAIN_SLOTS && remaining > 0; slot++) {
                    var current = planned[slot];
                    if (pass == 0 && (current.isEmpty() || !ItemStack.isSameItemSameComponents(current, stack))
                            || pass == 1 && !current.isEmpty()) continue;
                    int count = Math.min(remaining, stack.getMaxStackSize() - current.getCount());
                    if (count > 0) {
                        planned[slot] = stack.copyWithCount(current.getCount() + count);
                        remaining -= count;
                    }
                }
            }
            if (remaining > 0) remainingItems.add(new ItemAmount(item.item(), remaining, item.stack()));
        }
        var changes = new ArrayList<SlotChange>();
        for (int i = 0; i < MAIN_SLOTS; i++) {
            var current = player.getInventory().getItem(i);
            if (!ItemStack.matches(current, planned[i]))
                changes.add(new SlotChange(i, encode(player, current), encode(player, planned[i])));
        }
        return new Credit(changes, remainingItems);
    }

    private static ItemStack rewardStack(ServerPlayer player, ItemAmount amount) {
        if (amount.stack() != null) return decode(player, amount.stack());
        var item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(amount.item()));
        return item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item);
    }

    static String encode(ServerPlayer player, ItemStack stack) {
        return stack.isEmpty() ? "" : stack.save(player.registryAccess()).toString();
    }

    static ItemStack decode(ServerPlayer player, String encoded) {
        if (encoded.isEmpty()) return ItemStack.EMPTY;
        try {
            return ItemStack.parseOptional(player.registryAccess(), TagParser.parseTag(encoded));
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException exception) {
            throw new IllegalArgumentException("An encoded quest item is invalid.", exception);
        }
    }

    /**
     * Persist the inventory change and its receipt together in vanilla player data.
     * The world journal is removed only once the receipt is verified on disk.
     */
    static void apply(ServerPlayer player, Transfer transfer) throws IOException {
        var persistent = player.getPersistentData();
        String receipt = transfer.id().toString();
        if (!persistent.getString(RECEIPT).equals(receipt)) {
            var replacements = new ArrayList<ItemStack>();
            for (var change : transfer.slots()) {
                var current = player.getInventory().getItem(change.slot());
                var before = decode(player, change.before());
                var after = decode(player, change.after());
                if ((!change.before().isEmpty() && before.isEmpty()) || (!change.after().isEmpty() && after.isEmpty())
                        || !ItemStack.matches(current, before))
                    throw new IllegalStateException("Inventory recovery needs an administrator. Restore the affected slots first.");
                replacements.add(after);
            }
            for (int i = 0; i < replacements.size(); i++)
                player.getInventory().setItem(transfer.slots().get(i).slot(), replacements.get(i));
            if (transfer.experience() > 0) player.giveExperiencePoints(transfer.experience());
            persistent.putString(RECEIPT, receipt);
            player.getInventory().setChanged();
        }
        var server = player.serverLevel().getServer();
        ((PlayerDataStorageQuestAccessor) server).ffb$getPlayerDataStorage().save(player);
        if (server.isSingleplayerOwner(player.getGameProfile())) {
            server.saveEverything(true, true, true);
            var levelFile = server.getWorldPath(LevelResource.ROOT).resolve("level.dat");
            CompoundTag world = NbtIo.readCompressed(levelFile, NbtAccounter.unlimitedHeap());
            if (!world.getCompound("Data").getCompound("Player").getCompound("NeoForgeData")
                    .getString(RECEIPT).equals(receipt))
                throw new IOException("Integrated player inventory was not verified in level.dat");
        }
        var file = server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(transfer.player() + ".dat");
        if (Files.isRegularFile(file)) {
            CompoundTag saved = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            if (saved.getCompound("NeoForgeData").getString(RECEIPT).equals(receipt)) return;
        }
        throw new IOException("Player inventory transaction was not verified on disk for " + transfer.player());
    }
}
