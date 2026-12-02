package dev.fantasyfeudalism.questboard;

import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

@EventBusSubscriber(modid = QuestBoardMod.ID, value = Dist.CLIENT)
final class QuestBoardClient {
    @SubscribeEvent
    public static void register(RegisterMenuScreensEvent event) {
        event.<net.minecraft.world.inventory.ChestMenu, ContainerScreen>register(QuestBoardMod.MENU.get(), ContainerScreen::new);
    }
}
