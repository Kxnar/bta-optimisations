package fixture;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.renderer.GLRenderer;
import net.minecraft.client.render.renderer.Shaders;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;
import net.minecraft.client.render.texturepack.TexturePackCustom;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL41;

/** All resources are generated in the disposable launch directory. */
final class PackCheck {
    private static byte[] image(int color) throws IOException {
        var out = new ByteArrayOutputStream();
        var image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++)
            for (int x = 0; x < 16; x++)
                image.setRGB(x, y, x == 1 ? color & 0xffffff : x == 2 ? color & 0x7fffffff : color);
        if (!ImageIO.write(image, "png", out)) throw new IOException("PNG encoder");
        return out.toByteArray();
    }

    private static void refresh(Minecraft minecraft, int expected) throws Exception {
        int generation = TextureRegistry.reloadGeneration;
        List<Throwable> errors = new ArrayList<>();
        minecraft.textureManager.refreshTextures(errors);
        if (!errors.isEmpty() || TextureRegistry.reloadGeneration != generation + 1) throw new AssertionError(errors);
        var stone = TextureRegistry.getTexture("minecraft:block/stone");
        if (TextureRegistry.worldAtlas.colorImage.getRGB(stone.iconX, stone.iconY) != expected)
            throw new AssertionError("wrong pack priority or stale source");
        new Checks().atlas("pack");
    }

    // Exercise a real unlink and relink with the same Shader object, including fallback to pack sources.
    private static void relink(boolean stock) throws Exception {
        Shaders.reload();
        var program = Shaders.INTERFACE;
        if (!program.isEnabled()) throw new AssertionError("shader did not relink");
        if (Boolean.getBoolean("btaopt.uniforms")) {
            Object table = program.getClass().getMethod("btaopt$uniforms").invoke(program);
            if ((table != null) != stock) throw new AssertionError("shader cache lifetime");
        }
        float old = GLRenderer.getAlphaTest();
        int color = GLRenderer.getColor();
        var model = new Matrix4f(GLRenderer.modelM4f());
        int bound = GL41.glGetInteger(GL41.GL_CURRENT_PROGRAM);
        try {
            float[] read = new float[16];
            for (int i = 0; i < 64; i++) {
                float alpha = (i / 4 + 1) * 0.03125f;
                GLRenderer.setAlphaTest(alpha);
                GLRenderer.setColor4i(i / 2, 255 - i / 2, 127, 255);
                GLRenderer.modelM4f().m30((float) (i / 8));
                GLRenderer.globalSetUniforms(program);
                GLRenderer.globalSetUniforms(program);
                GL41.glGetUniformfv(program.id(), program.getUniform("uAlphaTest"), read);
                if (read[0] != alpha) throw new AssertionError("stale alpha");
                GL41.glGetUniformfv(program.id(), program.getUniform("uColor"), read);
                if (read[0] != (i / 2) / 255f || read[1] != (255 - i / 2) / 255f)
                    throw new AssertionError("stale color");
                GL41.glGetUniformfv(program.id(), program.getUniform("model"), read);
                if (read[12] != (float) (i / 8)) throw new AssertionError("stale matrix");
            }
        } finally {
            GLRenderer.modelM4f().set(model);
            GLRenderer.setAlphaTest(old);
            GLRenderer.setColor1i(color);
            GLRenderer.globalSetUniforms(program);
            GL41.glUseProgram(bound);
        }
        System.out.println("FIXTURE shader relink stock=" + stock + " passes=64");
    }

    static void verify(Minecraft minecraft) throws Exception {
        var stack = minecraft.texturePackList.selectedPacks;
        if (!stack.isEmpty()) throw new AssertionError("expected clean pack list");
        var stone = TextureRegistry.getTexture("minecraft:block/stone");
        int base = TextureRegistry.worldAtlas.colorImage.getRGB(stone.iconX, stone.iconY);
        int oldWidth = FontTrial.current(minecraft);
        var folder = Files.createDirectory(Path.of("pack-test"));
        String name = "assets/minecraft/textures/block/stone.png";
        var file = folder.resolve(name);
        Files.createDirectories(file.getParent());
        int red = 0xff990027, green = 0xff017942, blue = 0xff3478da;
        Files.write(file, image(red));
        var widths = folder.resolve("assets/minecraft/textures/gui/font/default/glyph_sizes.bin");
        Files.createDirectories(widths.getParent());
        byte[] metrics = new byte[65536];
        Arrays.fill(metrics, (byte) 7);
        Files.write(widths, metrics);
        var timestamp = Files.getLastModifiedTime(file);
        var archive = Path.of("pack-test.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(image(blue));
            zip.closeEntry();
        }
        var directory = new TexturePackCustom(folder.toFile());
        var zipped = new TexturePackCustom(archive.toFile());
        zipped.readZipFile();
        try {
            directory.readTexturePackManifest();
            zipped.readTexturePackManifest();
            stack.add(directory);
            refresh(minecraft, red);
            relink(false);
            FontTrial.glyphs(minecraft, 40);
            Arrays.fill(metrics, (byte) 15);
            Files.write(widths, metrics);
            Files.write(file, image(green));
            Files.setLastModifiedTime(file, timestamp);
            refresh(minecraft, green);
            FontTrial.glyphs(minecraft, 72);
            stack.add(zipped);
            refresh(minecraft, blue);
            Collections.swap(stack, 0, 1);
            refresh(minecraft, green);
            Files.delete(file);
            Files.delete(widths);
            refresh(minecraft, blue);
            stack.remove(zipped);
            refresh(minecraft, base);
        } finally {
            stack.clear();
            zipped.closeTexturePackFile();
        }
        refresh(minecraft, base);
        FontTrial.glyphs(minecraft, oldWidth);
        relink(true);
    }
}
