package fixture;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.dynamictexture.DynamicTextureCustom;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.pos.TilePos;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL41;

/** Deterministic camera turns with a supported opaque mesh, glass, glow, slabs and fences. */
final class AngleCheck {
    // The angle fixture can sample the edge of this animated atlas tile.
    // Real loader startup takes a variable number of client ticks. Advance
    // the live texture through a complete wrap, then compare equal phases.
    private static DynamicTextureCustom align(Minecraft minecraft) throws Exception {
        var live = minecraft.textureManager.dynamicTextures.values().stream()
                .filter(t -> "minecraft:block/portal_drift/magenta".equals(t.targetTexture.namespaceId.toString()))
                .findFirst()
                .orElseThrow();
        if (!(live instanceof DynamicTextureCustom sprite)) throw new AssertionError("unexpected animation");
        boolean advanced = false;
        for (int i = 0; i < 4096; i++) {
            minecraft.textureManager.updateDynamicTexture(sprite);
            if ((int) Scenario.field(sprite, "currentIndex") != 0) advanced = true;
            else if (advanced) return sprite;
        }
        throw new AssertionError("animation failed to wrap");
    }

    static void run(Minecraft minecraft) throws Exception {
        var w = minecraft.currentWorld;
        int width = minecraft.gameWindow.getWidthPixels(), height = minecraft.gameWindow.getHeightPixels();
        var pixels = BufferUtils.createByteBuffer(width * height * 4);
        var hash = MessageDigest.getInstance("SHA-256");
        var seen = new HashSet<String>();
        var dirty = (List<?>) Scenario.field(minecraft.renderGlobal, "dirtyChunks");
        TilePos pos = new TilePos();
        for (int x = -5; x <= 21; x++)
            for (int z = -5; z <= 21; z++) {
                int dx = x - 8, dz = z - 8, d = Math.max(Math.abs(dx), Math.abs(dz));
                if (d <= 3) continue;
                w.setBlockTypeNotify(pos.set(x, 91, z), ((x ^ z) & 2) == 0 ? Blocks.STONE : Blocks.BASALT);
                if (d == 13) {
                    for (int h = 92; h <= 97 + Math.floorMod(x + 2 * z, 4); h++)
                        w.setBlockTypeNotify(pos.set(x, h, z), ((x + z + h) & 3) == 0 ? Blocks.DIRT : Blocks.GRANITE);
                }
                if (d == 9 && ((x + z) & 1) == 0) {
                    w.setBlockTypeNotify(pos.set(x, 92, z), Blocks.GLOWSTONE);
                    for (int h = 93; h <= 96; h++) w.setBlockTypeNotify(pos.set(x, h, z), Blocks.GLASS);
                }
                if (d == 6)
                    w.setBlockTypeNotify(
                            pos.set(x, 92, z), (x + z) % 3 == 0 ? Blocks.FENCE_PLANKS_OAK : Blocks.SLAB_COBBLE_STONE);
            }
        long end = System.nanoTime() + 30_000_000_000L;
        for (int turn = 0; turn < 8; ++turn) {
            if (turn == 4) {
                for (int x = -4; x <= 20; x++) w.setBlockTypeNotify(pos.set(x, 96, -5), Blocks.GLASS);
            }
            int yaw = 45 * turn;
            minecraft.thePlayer.moveTo(8.5, 93, 8.5, yaw, 12);
            minecraft.thePlayer.yRotO = yaw;
            minecraft.thePlayer.xRotO = 12;
            while (w.updatingLighting())
                if (System.nanoTime() > end) throw new AssertionError("angle lighting timeout");
            while (!dirty.isEmpty()) {
                minecraft.renderGlobal.updateDirtyChunks(minecraft.activeCamera);
                if (System.nanoTime() > end) throw new AssertionError("angle mesh timeout");
            }
            // Include every frame of the rotating cull cycle, starting at the first
            // render after the turn, in addition to the last standalone image.
            for (int i = 0; i < 20; i++) {
                Checks.settle(minecraft);
                GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
                hash.update(pixels);
            }
            System.out.println("CHECK turnframes-" + yaw + " " + HexFormat.of().formatHex(hash.digest()));
            if (!dirty.isEmpty() || w.getLightingEngine().pendingUpdates() != 0)
                throw new AssertionError("angle work left over");
            GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
            hash.update(pixels.duplicate());
            String result = HexFormat.of().formatHex(hash.digest());
            if (!seen.add(result)) throw new AssertionError("identical views");
            System.out.println("CHECK angle-" + yaw + " " + result);
            var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            for (int y = height - 1; y >= 0; y--)
                for (int x = 0; x < width; x++) {
                    int rgb = (pixels.get() & 255) << 16 | (pixels.get() & 255) << 8 | (pixels.get() & 255);
                    pixels.get();
                    image.setRGB(x, y, rgb);
                }
            ImageIO.write(image, "png", new File("angle-" + yaw + ".png"));
        }

        var sprite = align(minecraft);
        var animation = MessageDigest.getInstance("SHA-256");
        var pan = MessageDigest.getInstance("SHA-256");
        var varying = new HashSet<String>();
        for (int i = 1; i <= 48; i++) {
            // Translate on two separate axes while rotating one full revolution.
            // The last view returns to the same coordinates as the eighth turn.
            int dx = i <= 24 ? i : 48 - i;
            int dz = i <= 12 ? i : i <= 36 ? 24 - i : i - 48;
            float angle = i == 48 ? 315 : (315 + i * 7.5f) % 360;
            minecraft.thePlayer.moveTo(8.5 + dx / 16.0, 93, 8.5 + dz / 16.0, angle, 12);
            minecraft.thePlayer.yRotO = angle;
            minecraft.thePlayer.xRotO = 12;
            minecraft.textureManager.updateDynamicTexture(sprite);
            for (int layer = 0; layer < sprite.targetTexture.parentAtlas.layerCount; layer++)
                animation.update(sprite.getImageData(layer));
            Checks.settle(minecraft);
            GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
            if (Boolean.getBoolean("fixture.capturePan")) {
                try (var stream = new FileOutputStream("pan-" + i + ".rgba")) {
                    var data = pixels.duplicate();
                    while (data.hasRemaining()) stream.getChannel().write(data);
                }
            }
            pan.update(pixels.duplicate());
            hash.update(pixels);
            varying.add(HexFormat.of().formatHex(hash.digest()));
        }
        if (varying.size() != 48 || !dirty.isEmpty() || w.getLightingEngine().pendingUpdates() != 0)
            throw new AssertionError("incomplete camera motion");
        System.out.println("CHECK animation-48 " + HexFormat.of().formatHex(animation.digest()));
        System.out.println("CHECK pan-48 " + HexFormat.of().formatHex(pan.digest()));
    }
}
