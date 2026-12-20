package fixture;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.terrain.*;
import net.minecraft.client.render.texture.stitcher.*;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.util.debug.Debug;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.pos.*;
import net.minecraft.core.world.save.mcregion.RegionFile;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL41;

final class Checks {
    private final MessageDigest digest;
    private final DataOutputStream data;

    Checks() throws Exception {
        digest = MessageDigest.getInstance("SHA-256");
        data = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
    }

    void report(String label) {
        System.out.println("CHECK " + label + " " + HexFormat.of().formatHex(digest.digest()));
    }

    void atlas() throws Exception {
        int count = 0;
        for (AtlasStitcher atlas : TextureRegistry.atlases) {
            for (var entry : atlas.iconMap.entrySet()) {
                var icon = entry.getValue();
                data.writeUTF(entry.getKey().toString());
                data.writeInt(icon.iconX);
                data.writeInt(icon.iconY);
                data.writeInt(icon.width);
                data.writeInt(icon.height);
                data.writeInt(icon.sourceImageWidth);
                data.writeInt(icon.sourceImageHeight);
                count++;
            }
            for (var layer : new TreeMap<>(atlas.layerImageMap).entrySet()) {
                data.writeUTF(layer.getKey());
                var image = layer.getValue();
                int width = image.getWidth();
                int height = image.getHeight();
                data.writeInt(width);
                data.writeInt(height);
                int[] row = new int[width];
                var bytes = ByteBuffer.allocate(width * 4);
                for (int y = 0; y < height; y++) {
                    image.getRGB(0, y, width, 1, row, 0, width);
                    bytes.asIntBuffer().put(row);
                    digest.update(bytes.array());
                }
            }
        }
        if (count == 0) throw new AssertionError("no icons");
        report("atlas-" + count);
    }

    void columns(Minecraft mc) throws Exception {
        Random rng = new Random(174110);
        for (int k = 0; k < 80; ++k) {
            var c = new Chunk(mc.currentWorld, new ChunkPos(-3, k));
            for (int i = 0; i < 16; ++i) {
                var section = c.getSection(i);
                if ((k + i) % 3 == 0) {
                    section.lightData = new byte[4096];
                    rng.nextBytes(section.lightData);
                }
                if (k == 0 || rng.nextBoolean()) continue;
                section.blocks = new short[4096];
                for (int j = 0; j < k*3; j++) {
                    section.blocks[rng.nextInt(4096)] = (short)(rng.nextInt(256) | 0xc000);
                }
            }
            c.recalcHeightmapAndLightmap();
            data.writeInt(c.averageBlockHeight);
            data.writeBoolean(c.isModified);
            for (short h : c.heightMap) data.writeShort(h);
            for (int i = 0; i < 16; ++i) {
                byte[] light = c.getSection(i).lightData;
                data.writeBoolean(light != null);
                if (light != null) digest.update(light);
            }
        }
        report("columns");
    }

    void region() throws Exception {
        File path = new File("probe.mcr");
        RegionFile f = new RegionFile(path);
        try {
            for (int n : new int[]{8193, 17, 65536, 1211}) {
                try (var out = f.getChunkDataOutputStream(31, 1)) {
                    for (int i = 0; i < n; ++i) out.writeInt(i * n);
                }
                try (var in = f.getChunkDataInputStream(31, 1)) {
                    for (int i = 0; i < n; ++i) if (in.readInt() != i*n) throw new AssertionError("region");
                    if (in.read() != -1) throw new AssertionError("trailing region data");
                }
            }
        } finally { f.close(); }
        byte[] bytes = Files.readAllBytes(path.toPath());
        Arrays.fill(bytes, 4096, 8192, (byte)0); // timestamps only
        digest.update(bytes);
        report("region");
    }

    void climate() throws Exception {
        var map = net.minecraft.core.world.biome.provider.BiomeProviderOverworld.class.getDeclaredField("brm");
        map.setAccessible(true);
        var lookup = Scenario.field(map.get(null), "lookup");
        byte[] cells = (byte[])Scenario.field(lookup, "lookup");
        if (cells.length != 6250000) throw new AssertionError("biome table");
        digest.update(cells);
        report("biomes");
    }

    void sound() throws Exception {
        var events = net.minecraft.client.sound.SoundRepository.SOUNDS.getAllEvents();
        int count = 0;
        for (var event : events) for (var entry : event.getEntryBag().getEntries()) {
            File file = (File)Scenario.field(entry, "file");
            for (int i = 0; i < 2; i++) {
                var actual = entry.getURL();
                if (file != null && file.exists()) {
                    if (!file.toURI().toURL().toExternalForm().equals(actual.toExternalForm()))
                        throw new AssertionError("sound URL");
                    count++;
                } else if (actual != null) throw new AssertionError("missing sound");
            }
            data.writeUTF(entry.name);
        }
        // Exercise a negative lookup, resource arrival, removal, directory and replacement.
        var event = events.get(0);
        var test = new net.minecraft.client.sound.SoundEntry(event,
                Minecraft.getMinecraft().texturePackList.getDefaultTexturePack(),
                "test.ogg", null, null, 1, 1, 1, 16, false, false, net.minecraft.client.sound.SoundEntry.Type.FILE);
        var field = test.getClass().getDeclaredField("file");
        field.setAccessible(true);
        Path temp = Files.createTempDirectory(Path.of("").toAbsolutePath(), "sounds");
        for (String name : List.of("sound #1.ogg", "other.ogg")) {
            var path = temp.resolve(name);
            field.set(test, path.toFile());
            if (test.getURL() != null) throw new AssertionError();
            Files.createFile(path);
            if (!test.getURL().toURI().equals(path.toUri())) throw new AssertionError();
            Files.delete(path);
            if (test.getURL() != null) throw new AssertionError();
            Files.createDirectory(path);
            if (!test.getURL().toURI().equals(path.toUri())) throw new AssertionError();
            Files.delete(path);
        }
        if (count == 0) throw new AssertionError("no sound files");
        report("sound-" + count);
    }

    void terrain() throws Exception {
        var rng = new Random(55331);
        ChunkGeneratorResult result = new ChunkGeneratorResult();
        for (int i = 0; i < 200000; ++i) {
            int x = rng.nextInt(18)-1, y = rng.nextInt(260)-2, z = rng.nextInt(18)-1;
            result.setBlock(x, y, z, rng.nextBoolean() ? Blocks.STONE.id() : Blocks.AIR.id());
            data.writeInt(result.getBlock(x, y, z));
        }
        for (int i = 0; i < 16; ++i)
            for (short id : result.getSectionBlocks(i)) data.writeShort(id);
        report("terrain");
    }

    static void audit(Minecraft mc, List<?> queue) throws Exception {
        var slots = (ChunkRenderer[])Scenario.field(mc.renderGlobal, "chunkRenderers");
        var expected = Collections.newSetFromMap(new IdentityHashMap<>());
        expected.addAll(queue);
        BitSet candidates = null;
        for (var field : mc.renderGlobal.getClass().getDeclaredFields()) {
            if (field.getType() == BitSet.class && field.getName().contains("candidates")) {
                field.setAccessible(true);
                candidates = (BitSet)field.get(mc.renderGlobal);
            }
        }
        for (int i = 0; i < slots.length; ++i) {
            if (candidates != null && candidates.get(i) == slots[i].isEmpty())
                throw new AssertionError("cull index " + i);
            if (queue.contains(slots[i]) != expected.contains(slots[i]))
                throw new AssertionError("dirty index " + i);
        }
    }

    static void edits(Minecraft mc, int frame) {
        var w = mc.currentWorld;
        // Touch unallocated sections above a negative seam, then remove their last blocks.
        if (frame == 40 || frame == 70) {
            for (int x = -2; x <= 2; ++x) for (int z = 14; z <= 18; ++z) {
                var pos = new TilePos(x, 32, z);
                var block = frame == 70 ? Blocks.AIR : (x == 0 ? Blocks.GLOWSTONE : Blocks.GLASS);
                if (!w.setBlockTypeNotify(pos, block)) throw new AssertionError("edit rejected " + pos);
            }
        }
        if (frame == 85 || frame == 110) {
            int x = frame == 85 ? -8 : 8;
            mc.thePlayer.moveTo(x+0.5, 7, 8.5, frame == 85 ? 180 : 0, 20);
            mc.renderGlobal.resortChunks(x, 7, 8);
        }
        if (frame == 130) mc.renderGlobal.allChanged();
    }

    // Same final-frame preparation as the visual oracle. No benchmark runs these steps.
    private static void settle(Minecraft mc) {
        mc.currentWorld.setWorldTime(0);
        mc.currentWorld.updateSkyBrightness();
        mc.currentWorld.updateSeasonAndLight();
        for (int i = 0; i < 300; i++) {
            mc.worldRenderer.fogManager.updateBrightness();
            mc.ppm.tick();
        }
        mc.guiToasts = new net.minecraft.client.gui.toasts.GuiElementToastsHud(mc);
        Debug.push("root");
        try {
            mc.renderer.beginRenderGame(1.0f);
            mc.ppm.render(1.0f);
            mc.worldRenderer.updateCameraAndRender(1.0f);
            mc.renderer.endRenderGame(1.0f);
        } finally { Debug.pop(); }
        GL41.glFinish();
        GL41.glBindFramebuffer(GL41.GL_READ_FRAMEBUFFER, 0);
        GL41.glReadBuffer(GL41.GL_BACK);
    }

    void scene(Minecraft mc) throws Exception {
        settle(mc);
        var renderers = (ChunkRenderer[])Scenario.field(mc.renderGlobal, "chunkRenderers");
        var vertex = ((TerrainRendererMultiDraw)mc.terrainRenderer).vertexBuffer;
        int previous = GL41.glGetInteger(GL41.GL_ARRAY_BUFFER_BINDING);
        GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, vertex.getVbo());
        int meshes = 0;
        var buf = BufferUtils.createByteBuffer(65536);
        for (ChunkRenderer r : renderers) {
            if (r.isDirty()) throw new AssertionError("dirty renderer");
            var pos = (TilePos)Scenario.field(r, "pos");
            data.writeInt(pos.x);
            data.writeInt(pos.y);
            data.writeInt(pos.z);
            data.writeByte(r.emptyBitSet);
            for (var entry : ((ChunkRendererMultiDraw)r).renderListEntries) {
                data.writeLong(entry == null ? 0L : entry.size);
                if (entry == null) continue;
                meshes++;
                for (long offset = 0; offset < entry.size; offset += buf.capacity()) {
                    buf.clear().limit((int)Math.min(buf.capacity(), entry.size - offset));
                    GL41.glGetBufferSubData(GL41.GL_ARRAY_BUFFER, entry.position + offset, buf);
                    digest.update(buf);
                }
            }
        }
        GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, previous);
        if (meshes == 0) throw new AssertionError("no geometry");
        report("vbo-" + meshes);
        for (int x = -1; x <= 1; ++x) for (int z = -1; z <= 1; ++z) {
            var chunk = mc.currentWorld.getChunkFromChunkCoords(x, z);
            for (int i = 0; i < 16; ++i) {
                var section = chunk.getSection(i);
                if (section.lightData != null) digest.update(section.lightData);
                if (section.blocks != null) for (short b : section.blocks) data.writeShort(b);
            }
        }
        report("seams");
        int width = mc.gameWindow.getWidthPixels(), height = mc.gameWindow.getHeightPixels();
        var pixels = BufferUtils.createByteBuffer(width * height * 4);
        GL41.glReadPixels(0, 0, width, height, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, pixels);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = height - 1; y >= 0; --y) {
            for (int x = 0; x < width; ++x) {
                int rgb = (pixels.get() & 255) << 16 | (pixels.get() & 255) << 8 | (pixels.get() & 255);
                pixels.get();
                image.setRGB(x, y, rgb);
            }
        }
        ImageIO.write(image, "png", new File("scene.png"));
    }
}
