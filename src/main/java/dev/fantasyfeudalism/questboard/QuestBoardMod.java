package dev.fantasyfeudalism.questboard;

import com.mojang.logging.LogUtils;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.slf4j.Logger;

@Mod(QuestBoardMod.ID)
public final class QuestBoardMod {
    static final String ID = "ffb";
    static final Logger LOGGER = LogUtils.getLogger();
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(ID);
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(ID);
    private static final DeferredRegister<CreativeModeTab> TABS = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, ID);
    private static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(Registries.MENU, ID);
    static final DeferredHolder<MenuType<?>, MenuType<QuestMenu>> MENU = MENUS.register("quest_board",
            () -> new MenuType<>(QuestMenu::client, FeatureFlags.VANILLA_SET));
    static final DeferredBlock<QuestBoardBlock> BOARD = BLOCKS.register("quest_board",
            () -> new QuestBoardBlock(BlockBehaviour.Properties.of().strength(3.0F, 3600000.0F)
                    .sound(SoundType.WOOD).noOcclusion().pushReaction(PushReaction.BLOCK)));
    static final DeferredItem<Item> SEALED_PARCEL = ITEMS.register("sealed_parcel", () -> new Item(new Item.Properties().stacksTo(1)));
    static final DeferredItem<BlockItem> BOARD_ITEM = ITEMS.register("quest_board",
            () -> new BlockItem(BOARD.get(), new Item.Properties()));
    static final DeferredHolder<CreativeModeTab, CreativeModeTab> BOARD_TAB = TABS.register("quest_board",
            () -> CreativeModeTab.builder()
                    .title(Component.translatable("itemGroup.ffb.quest_board"))
                    .icon(BOARD_ITEM::toStack)
                    .displayItems((parameters, output) -> output.accept(BOARD_ITEM.get()))
                    .build());

    private static QuestRuntime active;

    public QuestBoardMod(IEventBus bus) {
        BLOCKS.register(bus);
        ITEMS.register(bus);
        TABS.register(bus);
        MENUS.register(bus);
        bus.addListener(this::creative);
        bus.addListener(this::registerPayloads);
        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent e) -> QuestCommands.register(e.getDispatcher()));
        NeoForge.EVENT_BUS.addListener(this::start);
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent e) -> { if (runtime(e.getServer()) != null) active = null; });
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post e) -> { if (runtime(e.getServer()) != null) active.tick(); });
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer player && runtime(player.serverLevel().getServer()) != null)
                active.login(player);
        });
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, (LivingDeathEvent e) -> {
            if (e.getEntity().level() instanceof net.minecraft.server.level.ServerLevel level
                    && runtime(level.getServer()) != null) active.killed(e);
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post e) -> {
            if (e.getEntity().level() instanceof net.minecraft.server.level.ServerLevel level
                    && runtime(level.getServer()) != null) active.bossCombat(e);
        });
        NeoForge.EVENT_BUS.addListener((BlockEvent.BreakEvent e) -> {
            if (e.getState().getBlock() instanceof QuestBoardBlock && !e.getPlayer().hasPermissions(2)) e.setCanceled(true);
        });
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, (net.neoforged.neoforge.event.entity.player.ItemFishedEvent e) -> {
            if (!e.isCanceled() && e.getEntity() instanceof ServerPlayer player && runtime(player.serverLevel().getServer()) != null)
                for (var stack : e.getDrops()) active.eventProgress(player, QuestDefinition.Kind.FISH,
                        net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                        player.serverLevel(), e.getHookEntity().blockPosition(), stack.getCount(), null);
        });
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, (net.neoforged.neoforge.event.entity.living.LivingDropsEvent e) -> {
            if (e.isCanceled() || !(e.getSource().getEntity() instanceof ServerPlayer player) || player.isCreative() || player.isSpectator()) return;
            if (e.getEntity() instanceof net.minecraft.world.entity.player.Player) return;
            for (var drop : e.getDrops())
                drop.getPersistentData().putInt("ffb_natural_mob_loot", drop.getItem().getCount());
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent.Post e) -> {
            if (!(e.getPlayer() instanceof ServerPlayer player) || runtime(player.serverLevel().getServer()) == null
                    || e.getItemEntity().getPersistentData().getInt("ffb_natural_mob_loot") <= 0) return;
            var data = e.getItemEntity().getPersistentData();
            int remaining = data.getInt("ffb_natural_mob_loot");
            int count = Math.min(remaining, e.getOriginalStack().getCount() - e.getCurrentStack().getCount());
            if (count <= 0) return;
            data.putInt("ffb_natural_mob_loot", remaining - count);
            active.eventProgress(player, QuestDefinition.Kind.LOOT_DROP,
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(e.getOriginalStack().getItem()).toString(),
                    player.serverLevel(), e.getItemEntity().blockPosition(), count, e.getItemEntity().getUUID() + ":" + remaining);
        });
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.brewing.PlayerBrewedPotionEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer player && runtime(player.serverLevel().getServer()) != null)
                active.brewed(player, e.getStack());
        });
    }

    private void registerPayloads(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1");
        registrar.playToClient(QuestBoardView.TYPE, QuestBoardView.CODEC, (view, context) -> QuestBoardClient.receive(view));
        registrar.playToServer(QuestBoardView.Click.TYPE, QuestBoardView.Click.CODEC, (click, context) -> {
            if (context.player() instanceof ServerPlayer player && player.containerMenu instanceof QuestMenu questMenu)
                questMenu.handle(click, player);
        });
    }

    private void creative(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) event.accept(BOARD_ITEM.get());
    }

    private void start(ServerStartedEvent event) {
        try {
            active = new QuestRuntime(event.getServer());
            active.ledger.tick(QuestRuntime.now());
        } catch (Exception ex) {
            active = null;
            LOGGER.error("Quest Board could not load. Restore or correct its config and world data.", ex);
        }
    }

    static QuestRuntime runtime(MinecraftServer server) {
        return active != null && active.server == server ? active : null;
    }
}
