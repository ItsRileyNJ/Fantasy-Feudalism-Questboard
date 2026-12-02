package dev.fantasyfeudalism.questboard;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

@EventBusSubscriber(modid = QuestBoardMod.ID, value = Dist.CLIENT)
final class QuestBoardClient {
    static void receive(QuestBoardView view) {
        var player = Minecraft.getInstance().player;
        if (player != null && player.containerMenu instanceof QuestMenu menu) menu.receive(view);
    }

    @SubscribeEvent
    public static void register(RegisterMenuScreensEvent event) {
        event.register(QuestBoardMod.MENU.get(), QuestBoardScreen::new);
    }
}
