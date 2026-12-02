package dev.fantasyfeudalism.questboard;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.client.renderer.block.model.BlockModelDefinition;

public final class QuestBoardModelTest {
    public static void main(String[] args) throws Exception {
        var board = model("block/quest_board");
        var invisiblePart = model("block/quest_board_part");
        var held = model("item/quest_board");
        require(board.getElements().size() == 25, "Missing board geometry");
        require(invisiblePart.getElements().isEmpty(), "An additional part would render overlapping geometry");
        require(held.getDependencies().stream().anyMatch(key -> key.toString().equals("ffb:block/quest_board")),
                "The held item does not render the board");
        var atlas = ImageIO.read(resource("textures/block/quest_board.png"));
        require(atlas.getWidth() == 128 && atlas.getHeight() == 128, "Atlas dimensions changed");
        for (var element : board.getElements()) {
            require(element.faces.size() == 6, "Incomplete board cuboid");
            for (var face : element.faces.values()) {
                require(face.texture().equals("#atlas"), "Board face missing atlas reference");
                var uv = face.uv().uvs;
                for (int x = (int) (uv[0] * 8); x < (int) Math.ceil(uv[2] * 8); x++) {
                    for (int y = (int) (uv[1] * 8); y < (int) Math.ceil(uv[3] * 8); y++) {
                        require((atlas.getRGB(x, y) >>> 24) == 255, "A board face samples a transparent atlas pixel");
                    }
                }
            }
        }
        try (var reader = new InputStreamReader(resource("blockstates/quest_board.json"), StandardCharsets.UTF_8)) {
            var variants = BlockModelDefinition.fromStream(new BlockModelDefinition.Context(), reader).getVariants();
            require(variants.size() == 24, "Missing board facing or part");
            for (String facing : new String[] {"north", "south", "east", "west"}) {
                for (int part = 0; part < 6; part++) {
                    var model = variants.get("facing=" + facing + ",part=" + part).getVariants().getFirst().getModelLocation();
                    require(model.toString().equals(part == 1 ? "ffb:block/quest_board" : "ffb:block/quest_board_part"),
                            "Board part is wired to the wrong model");
                }
            }
        }
        System.out.println("Minecraft model parser verified 25 cuboids, 150 textured faces, and 24 board states.");
    }

    private static BlockModel model(String name) throws Exception {
        try (var reader = new InputStreamReader(resource("models/" + name + ".json"), StandardCharsets.UTF_8)) {
            return BlockModel.fromStream(reader);
        }
    }

    private static InputStream resource(String path) {
        var file = QuestBoardModelTest.class.getResourceAsStream("/assets/ffb/" + path);
        if (file == null) throw new IllegalStateException("Missing quest board resource " + path);
        return file;
    }

    private static void require(boolean condition, String error) {
        if (!condition) throw new IllegalStateException(error);
    }
}
