package fixture;

import java.security.MessageDigest;
import java.util.HexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.particle.Particle;
import net.minecraft.client.render.tessellator.TessellatorParticle;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL41;

/** Render live callbacks on both sides of the camera, with a large crossing billboard. */
final class ParticleFrames {
    static void check(Minecraft minecraft) throws Exception {
        var engine = minecraft.particleEngine;
        engine.setWorld(minecraft.currentWorld);
        int width = minecraft.gameWindow.getWidthPixels(), height = minecraft.gameWindow.getHeightPixels();
        var pixels = BufferUtils.createByteBuffer(width * height * 4);
        var hash = MessageDigest.getInstance("SHA-256");
        var icon = TextureRegistry.getTexture("minecraft:block/stone");
        int[] calls = {0};
        class Billboard extends Particle {
            final int index;

            Billboard(int i, int x, int z) {
                super(minecraft.currentWorld, 8.5 + x, 94 + (i % 3) * .375, 8.5 + z, 0, 0, 0);
                index = i;
            }

            @Override
            public void init() {}

            @Override
            public void render(TessellatorParticle t, float partial) {
                calls[0]++;
                t.setColorOpaque3i(120 + index % 110, 255, 255);
                t.addParticle(
                        x,
                        y,
                        z,
                        index == 0 ? 4 : .125f,
                        icon.getIconUMin(),
                        icon.getIconVMin(),
                        icon.getIconUSize(),
                        icon.getIconVSize());
                hash.update((byte) index);
            }
        }
        try {
            engine.add(new Billboard(0, 0, -1));
            int n = 1;
            for (int x = -9; x <= 9; x++) for (int z = -9; z <= 9; z++) engine.add(new Billboard(n++, x, z));
            for (int yaw = 0; yaw < 360; yaw += 45) {
                minecraft.thePlayer.moveTo(8.5, 93, 8.5, yaw, 12);
                minecraft.thePlayer.yRotO = yaw;
                minecraft.thePlayer.xRotO = 12;
                Checks.settle(minecraft);
                GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels.clear());
                hash.update(pixels);
            }
            if (calls[0] < 8 * 300) throw new AssertionError("missing particle callbacks");
            System.out.println(
                    "CHECK billboards-" + calls[0] + " " + HexFormat.of().formatHex(hash.digest()));
        } finally {
            engine.setWorld(minecraft.currentWorld);
        }
    }
}
