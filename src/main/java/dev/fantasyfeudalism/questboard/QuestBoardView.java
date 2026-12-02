package dev.fantasyfeudalism.questboard;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.codec.StreamDecoder;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

record QuestBoardView(int containerId, int revision, QuestBoardView.Page page, QuestBoardView.Section section,
        String heading, String summary, String description, String notice, int pageNumber, int pageCount,
        List<Button> tabs, List<Button> sections, List<Row> rows, List<Button> actions,
        Button back, Button previous, Button next, ItemStack preview) implements CustomPacketPayload {
    static final Type<QuestBoardView> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(QuestBoardMod.ID, "board_view"));
    static final StreamCodec<RegistryFriendlyByteBuf, QuestBoardView> CODEC = StreamCodec.ofMember(QuestBoardView::write,
            QuestBoardView::read);

    enum Page { AVAILABLE, LOG, INBOX }
    enum Section { LIST, OVERVIEW, OBJECTIVES, REWARDS }
    record Button(int id, String label, String help) {}
    record Row(String title, String summary, int progress, int target, Button button) {}

    @Override
    public Type<QuestBoardView> type() { return TYPE; }

    private void write(RegistryFriendlyByteBuf out) {
        out.writeVarInt(containerId);
        out.writeVarInt(revision);
        out.writeEnum(page);
        out.writeEnum(section);
        out.writeUtf(heading);
        out.writeUtf(summary);
        out.writeUtf(description);
        out.writeUtf(notice);
        out.writeVarInt(pageNumber);
        out.writeVarInt(pageCount);
        out.writeCollection(tabs, QuestBoardView::writeButton);
        out.writeCollection(sections, QuestBoardView::writeButton);
        out.writeCollection(rows, (buf, row) -> {
            buf.writeUtf(row.title());
            buf.writeUtf(row.summary());
            buf.writeVarInt(row.progress());
            buf.writeVarInt(row.target());
            buf.writeNullable(row.button(), QuestBoardView::writeButton);
        });
        out.writeCollection(actions, QuestBoardView::writeButton);
        out.writeNullable(back, QuestBoardView::writeButton);
        out.writeNullable(previous, QuestBoardView::writeButton);
        out.writeNullable(next, QuestBoardView::writeButton);
        ItemStack.OPTIONAL_STREAM_CODEC.encode(out, preview);
    }

    private static QuestBoardView read(RegistryFriendlyByteBuf in) {
        return new QuestBoardView(in.readVarInt(), in.readVarInt(), in.readEnum(Page.class), in.readEnum(Section.class),
                in.readUtf(), in.readUtf(), in.readUtf(), in.readUtf(), in.readVarInt(), in.readVarInt(),
                readList(in, 3, QuestBoardView::readButton), readList(in, 3, QuestBoardView::readButton),
                readList(in, 5, buf -> new Row(buf.readUtf(), buf.readUtf(), buf.readVarInt(), buf.readVarInt(),
                        buf.readNullable(QuestBoardView::readButton))), readList(in, 3, QuestBoardView::readButton),
                in.readNullable(QuestBoardView::readButton), in.readNullable(QuestBoardView::readButton),
                in.readNullable(QuestBoardView::readButton), ItemStack.OPTIONAL_STREAM_CODEC.decode(in));
    }

    private static <T> List<T> readList(FriendlyByteBuf in, int maximum, StreamDecoder<? super FriendlyByteBuf, T> reader) {
        return in.readCollection(FriendlyByteBuf.limitValue(ArrayList::new, maximum), reader);
    }

    private static void writeButton(FriendlyByteBuf out, Button button) {
        out.writeVarInt(button.id());
        out.writeUtf(button.label());
        out.writeUtf(button.help());
    }

    private static Button readButton(FriendlyByteBuf in) {
        return new Button(in.readVarInt(), in.readUtf(), in.readUtf());
    }

    record Click(int containerId, int revision, int button) implements CustomPacketPayload {
        static final Type<Click> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(QuestBoardMod.ID, "board_click"));
        static final StreamCodec<FriendlyByteBuf, Click> CODEC = StreamCodec.ofMember(
                (message, out) -> {
                    out.writeVarInt(message.containerId());
                    out.writeVarInt(message.revision());
                    out.writeVarInt(message.button());
                },
                in -> new Click(in.readVarInt(), in.readVarInt(), in.readVarInt()));

        @Override
        public Type<Click> type() { return TYPE; }
    }
}
