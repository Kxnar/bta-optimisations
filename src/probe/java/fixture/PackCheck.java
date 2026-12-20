package fixture;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;
import net.minecraft.client.render.texturepack.TexturePackCustom;

/** All resources are generated in the disposable launch directory. */
final class PackCheck {
    private static byte[] image(int color) throws IOException {
        var out = new ByteArrayOutputStream();
        var image = new BufferedImage(16,16,BufferedImage.TYPE_INT_ARGB);
        for (int y=0; y<16; y++) for (int x=0; x<16; x++)
            image.setRGB(x,y,x == 1 ? color & 0xffffff : x == 2 ? color & 0x7fffffff : color);
        if (!ImageIO.write(image,"png",out)) throw new IOException("PNG encoder");
        return out.toByteArray();
    }

    private static void refresh(Minecraft mc, int expected) throws Exception {
        int generation = TextureRegistry.reloadGeneration;
        List<Throwable> errors = new ArrayList<>();
        mc.textureManager.refreshTextures(errors);
        if (!errors.isEmpty() || TextureRegistry.reloadGeneration != generation+1) throw new AssertionError(errors);
        var stone = TextureRegistry.getTexture("minecraft:block/stone");
        if (TextureRegistry.worldAtlas.colorImage.getRGB(stone.iconX,stone.iconY) != expected)
            throw new AssertionError("wrong pack priority or stale source");
        new Checks().atlas("pack");
    }

    static void verify(Minecraft mc) throws Exception {
        var stack = mc.texturePackList.selectedPacks;
        if (!stack.isEmpty()) throw new AssertionError("expected clean pack list");
        var stone = TextureRegistry.getTexture("minecraft:block/stone");
        int base = TextureRegistry.worldAtlas.colorImage.getRGB(stone.iconX,stone.iconY);
        int oldWidth=FontTrial.current(mc);
        var folder = Files.createDirectory(Path.of("pack-test"));
        String name = "assets/minecraft/textures/block/stone.png";
        var file = folder.resolve(name);
        Files.createDirectories(file.getParent());
        int red=0xff990027, green=0xff017942, blue=0xff3478da;
        Files.write(file,image(red));
        var widths=folder.resolve("assets/minecraft/textures/gui/font/default/glyph_sizes.bin");
        Files.createDirectories(widths.getParent());
        byte[] metrics=new byte[65536];
        Arrays.fill(metrics,(byte)7);
        Files.write(widths,metrics);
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
            refresh(mc,red);
            FontTrial.glyphs(mc,40);
            Arrays.fill(metrics,(byte)15);
            Files.write(widths,metrics);
            Files.write(file,image(green));
            Files.setLastModifiedTime(file,timestamp);
            refresh(mc,green);
            FontTrial.glyphs(mc,72);
            stack.add(zipped);
            refresh(mc,blue);
            Collections.swap(stack,0,1);
            refresh(mc,green);
            Files.delete(file);
            Files.delete(widths);
            refresh(mc,blue);
            stack.remove(zipped);
            refresh(mc,base);
        } finally {
            stack.clear();
            zipped.closeTexturePackFile();
        }
        refresh(mc,base);
        FontTrial.glyphs(mc,oldWidth);
    }
}
