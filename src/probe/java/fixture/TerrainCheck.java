package fixture;

import com.mojang.nbt.NbtIo;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;
import java.util.TreeMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.block.entity.TileEntity;
import net.minecraft.core.net.command.util.CommandHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.generate.chunk.perlin.overworld.ChunkGeneratorOverworld;
import net.minecraft.core.world.pos.ChunkPos;

final class TerrainCheck {
    private final MessageDigest digest;
    private final DataOutputStream out;
    private final ByteBuffer words = ByteBuffer.allocate(8192);

    TerrainCheck() throws Exception {
        digest = MessageDigest.getInstance("SHA-256");
        out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
    }

    private void array(byte[] bytes) throws IOException {
        out.writeInt(bytes == null ? -1 : bytes.length);
        if (bytes != null) out.write(bytes);
    }

    void state(Chunk chunk) throws IOException {
        out.writeInt(chunk.pos.x);
        out.writeInt(chunk.pos.z);
        out.writeBoolean(chunk.isTerrainPopulated);
        out.writeInt(chunk.averageBlockHeight);
        for (var values : new double[][] {chunk.temperature, chunk.humidity, chunk.variety})
            for (double v : values) out.writeLong(Double.doubleToRawLongBits(v));
        for (short h : chunk.heightMap) out.writeShort(h);
        for (int i = 0; i < 16; ++i) {
            var section = chunk.getSection(i);
            out.writeBoolean(section.blocks != null);
            if (section.blocks != null) {
                words.asShortBuffer().put(section.blocks);
                out.write(words.array(), 0, section.blocks.length * 2);
            }
            array(section.lightData);
            array(section.biome);
            array(section.data == null ? null : section.data.data);
        }
        var tiles = new TreeMap<Integer, TileEntity>();
        chunk.tileEntityMap.forEach((p, te) -> tiles.put(p.x() | p.z() << 4 | p.y() << 8, te));
        out.writeInt(tiles.size());
        for (var entry : tiles.entrySet()) {
            out.writeInt(entry.getKey());
            NbtIo.write(CommandHelper.tagFrom(entry.getValue()), out);
        }
    }

    String finish() {
        return HexFormat.of().formatHex(digest.digest());
    }

    static void population(Minecraft minecraft) throws Exception {
        var trace = new TerrainCheck();
        World world = minecraft.currentWorld;
        var provider = world.getChunkProvider();
        int ox = -613, oz = 427;
        provider.setCurrentChunkOver(new ChunkPos(ox, oz));
        // TicksOnUnload is part of the saved payload. Begin both remote edits at the same time.
        world.setWorldTime(75000L);
        world.rand.setSeed(764895);
        try (var overlay = new PopulationShadow()) {
            populate(trace, world, ox, oz);
        }
        System.out.println("CHECK population-25 " + trace.finish());
    }

    private static void populate(TerrainCheck trace, World world, int ox, int oz) throws Exception {
        var provider = world.getChunkProvider();
        var area = new ArrayList<Chunk>();
        for (int x = -2; x <= 2; x++)
            for (int z = -2; z <= 2; z++) {
                var pos = new ChunkPos(ox + x, oz + z);
                var chunk = provider.provideChunk(pos, true);
                if (!chunk.isAtLocation(pos) || !chunk.isLoaded) throw new AssertionError("missing fixture chunk");
                area.add(chunk);
                trace.out.writeInt(area.size());
                for (var c : area) trace.out.writeBoolean(c.isTerrainPopulated);
            }
        for (int x = -1; x <= 1; x++)
            for (int z = -1; z <= 1; z++) {
                var pos = new ChunkPos(ox + x, oz + z);
                provider.populate(pos);
                if (!provider.provideChunk(pos, true).isTerrainPopulated)
                    throw new AssertionError("missing decoration");
                for (var c : area) trace.state(c);
            }
        provider.tick();
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (world.updatingLighting()) if (System.nanoTime() > deadline) throw new AssertionError("lighting timeout");
        if (world.getLightingEngine().pendingUpdates() != 0) throw new AssertionError("lighting remained");
        for (var c : area) trace.state(c);
        trace.out.writeLong(world.rand.nextLong());
    }

    static void trial(Minecraft minecraft) throws Exception {
        var gen = new ChunkGeneratorOverworld(minecraft.currentWorld);
        var trace = new TerrainCheck();
        var samples = new Chunk[96];
        var axes = new int[192];
        var rng = new Random(11235);
        for (int i = 0; i < axes.length; i++) axes[i] = rng.nextInt(400000) - 200000;
        if (Boolean.getBoolean("fixture.repeatTerrain")) for (int i = 16; i < axes.length; i++) axes[i] = axes[i % 16];
        String expected = null;
        for (int pass = 0; pass < 4; ++pass) {
            long start = System.nanoTime();
            for (int i = 0; i < samples.length; ++i) samples[i] = gen.generate(axes[2 * i], axes[2 * i + 1]);
            long dt = System.nanoTime() - start;
            for (var chunk : samples) trace.state(chunk);
            String result = trace.finish();
            if (expected == null) expected = result;
            if (!expected.equals(result)) throw new AssertionError("terrain changed between passes");
            System.out.println("TERRAIN " + pass + " " + dt + " " + result);
            Arrays.fill(samples, null);
        }
    }
}
