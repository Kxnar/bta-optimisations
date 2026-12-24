package fixture;

import com.mojang.nbt.tags.CompoundTag;
import com.mojang.nbt.tags.ListTag;
import it.unimi.dsi.fastutil.ints.Int2ObjectArrayMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.awt.image.BufferedImage;
import java.io.DataOutputStream;
import java.io.File;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import javax.imageio.ImageIO;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.guidebook.GuidebookPageManager;
import net.minecraft.client.gui.guidebook.GuidebookSections;
import net.minecraft.client.gui.guidebook.crafting.GuidebookSectionCrafting;
import net.minecraft.client.gui.guidebook.crafting.RecipeEntryCraftingGroup;
import net.minecraft.client.gui.guidebook.crafting.RecipePageCrafting;
import net.minecraft.client.gui.toasts.GuiElementToastsHud;
import net.minecraft.client.option.GameSettings;
import net.minecraft.client.player.controller.PlayerControllerSP;
import net.minecraft.client.render.dynamictexture.DynamicTexture;
import net.minecraft.client.render.particle.Particle;
import net.minecraft.client.render.terrain.ChunkRenderer;
import net.minecraft.client.render.terrain.ChunkRendererMultiDraw;
import net.minecraft.client.render.terrain.TerrainRendererMultiDraw;
import net.minecraft.client.render.terrain.VertexBuffer;
import net.minecraft.client.render.texture.stitcher.AtlasStitcher;
import net.minecraft.client.render.texture.stitcher.IconCoordinate;
import net.minecraft.client.render.texture.stitcher.TextureRegistry;
import net.minecraft.client.sound.SoundEntry;
import net.minecraft.client.sound.SoundRepository;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.data.registry.Registries;
import net.minecraft.core.data.registry.recipe.RecipeSymbol;
import net.minecraft.core.data.registry.recipe.SearchQuery;
import net.minecraft.core.data.registry.recipe.entry.RecipeEntryCraftingShaped;
import net.minecraft.core.data.registry.recipe.entry.RecipeEntryCraftingShapeless;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.item.Items;
import net.minecraft.core.player.inventory.container.ContainerCrafting;
import net.minecraft.core.util.collection.NamespaceID;
import net.minecraft.core.util.debug.Debug;
import net.minecraft.core.world.Dimension;
import net.minecraft.core.world.PortalHandler;
import net.minecraft.core.world.SpawnerMobs;
import net.minecraft.core.world.World;
import net.minecraft.core.world.biome.provider.BiomeProviderOverworld;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.chunk.ChunkCache;
import net.minecraft.core.world.chunk.ChunkLoaderRegionAsync;
import net.minecraft.core.world.chunk.ChunkSection;
import net.minecraft.core.world.chunk.provider.ChunkProviderThreaded;
import net.minecraft.core.world.chunk.reader.ChunkReader;
import net.minecraft.core.world.chunk.reader.ChunkReaderVersion2;
import net.minecraft.core.world.chunk.reader.ChunkReaderVersion3;
import net.minecraft.core.world.config.spawning.SpawnerConfig;
import net.minecraft.core.world.generate.chunk.ChunkGeneratorResult;
import net.minecraft.core.world.generate.chunk.perlin.overworld.ChunkGeneratorOverworld;
import net.minecraft.core.world.generate.chunk.perlin.overworld.DensityGeneratorOverworld;
import net.minecraft.core.world.pos.ChunkPos;
import net.minecraft.core.world.pos.ChunkSectionTilePos;
import net.minecraft.core.world.pos.TilePos;
import net.minecraft.core.world.save.mcregion.RegionFile;
import net.minecraft.core.world.save.mcregion.RegionFileCache;
import org.joml.primitives.AABBd;
import org.joml.primitives.AABBdc;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL41;
import org.lwjgl.opengl.GL43;

final class Checks {
    private final MessageDigest digest;
    final DataOutputStream data;

    Checks() throws Exception {
        digest = MessageDigest.getInstance("SHA-256");
        data = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
    }

    String finish() {
        return HexFormat.of().formatHex(digest.digest());
    }

    void report(String label) {
        System.out.println("CHECK " + label + " " + finish());
    }

    void atlas() throws Exception {
        atlas("atlas");
    }

    void atlas(String name) throws Exception {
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
        report(name + "-" + count);
    }

    void generation(Minecraft minecraft) throws Exception {
        var world = minecraft.currentWorld;
        if (!(world.getBiomeProvider() instanceof BiomeProviderOverworld))
            throw new AssertionError("expected the overworld");
        var generator = new ChunkGeneratorOverworld(world);
        var density = new DensityGeneratorOverworld(world);
        // The test owns this generator. These chunks never enter the provider or the save.
        Random positions = new Random(115279);
        Chunk[] chunks = new Chunk[64];
        for (int i = 0; i < chunks.length; ++i) {
            int x = i < 16 ? (i & 3) - 2 : positions.nextInt(3000000) - 1500000;
            int z = i < 16 ? (i >> 2) - 2 : positions.nextInt(3000000) - 1500000;
            Chunk chunk = chunks[i] = generator.generate(x, z);
            data.writeInt(chunk.pos.x);
            data.writeInt(chunk.pos.z);
            for (double[] a :
                    new double[][] {chunk.temperature, chunk.humidity, chunk.variety, density.generateDensityMap(chunk)
                    }) for (double v : a) data.writeLong(Double.doubleToRawLongBits(v));
            for (short value : chunk.heightMap) data.writeShort(value);
            data.writeInt(chunk.averageBlockHeight);
            for (int j = 0; j < 16; ++j) {
                var section = chunk.getSection(j);
                data.writeBoolean(section.blocks != null);
                if (section.blocks != null) for (short value : section.blocks) data.writeShort(value);
                data.writeBoolean(section.lightData != null);
                if (section.lightData != null) digest.update(section.lightData);
                digest.update(section.biome);
            }
        }
        report("generation-" + chunks.length);
        if (Boolean.getBoolean("fixture.densityBench")) {
            // Isolate the worker on this private generator, without changing the active world.
            var flag = Arrays.stream(density.getClass().getDeclaredFields())
                    .filter(f -> f.getName().contains("opt$pair"))
                    .findFirst()
                    .orElseThrow();
            flag.setAccessible(true);
            if (!flag.getBoolean(density) || Boolean.getBoolean("btaopt.audit"))
                throw new AssertionError("requires an active worker without audit overhead");
            for (char mode : "ABABBAABBAAB".toCharArray()) {
                flag.setBoolean(density, mode == 'B');
                long start = System.nanoTime();
                double[][] maps = new double[256][];
                for (int j = 0; j < maps.length; j++) maps[j] = density.generateDensityMap(chunks[j % chunks.length]);
                long elapsed = System.nanoTime() - start;
                for (double[] values : maps) for (double v : values) data.writeLong(Double.doubleToRawLongBits(v));
                System.out.println("DENSITY " + mode + " " + elapsed + " " + finish());
            }
        }
    }

    void weather(Minecraft minecraft) throws Exception {
        var world = minecraft.currentWorld;
        var rng = new Random(768497L);
        // Swap only private fixture arrays and always restore the exact original references.
        for (int cx = -2; cx <= 1; cx++)
            for (int cz = -2; cz <= 1; cz++) {
                var chunk = world.getChunkFromChunkCoords(cx, cz);
                short[][] saved = new short[16][];
                for (int i = 0; i < 16; i++) saved[i] = chunk.getSection(i).blocks;
                try {
                    for (int i = 0; i < 16; i++) {
                        var section = chunk.getSection(i);
                        section.blocks = rng.nextBoolean() ? null : new short[4096];
                        if (section.blocks != null)
                            for (int k = 0; k < 37; k++)
                                section.blocks[rng.nextInt(4096)] = (short) (0xc000
                                        | (rng.nextBoolean() ? Blocks.STONE.id() : Blocks.FLUID_WATER_STILL.id()));
                    }
                    for (int j : new int[] {0, 15}) {
                        var section = chunk.getSection(j);
                        if (section.blocks == null) section.blocks = new short[4096];
                        section.blocks[j << 8] = (short) Blocks.STONE.id();
                    }
                    for (int i = 0; i < 256; i++)
                        data.writeInt(world.findTopSolidBlock(16 * cx + (i & 15), 16 * cz + (i >> 4)));
                } finally {
                    for (int i = 0; i < 16; i++) chunk.getSection(i).blocks = saved[i];
                }
            }
        report("weather-4096");
    }

    void lighting(Minecraft minecraft) throws Exception {
        var engine = LightTrace.engine(minecraft.currentWorld);
        var boxes = (List<?>) Scenario.field(engine, "lightingToUpdate");
        Set<Object> identities = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Object> live = Collections.newSetFromMap(new IdentityHashMap<>());
        var rng = new Random(29982L);
        int reused = 0;
        for (int batch = 0; batch < 8; batch++) {
            for (int j = 0; j < 410; j++) {
                int x = rng.nextInt(48) - 24, z = rng.nextInt(48) - 24, y = 64 + rng.nextInt(128);
                var layer = LightLayer.values()[j & 1];
                engine.scheduleLightingUpdate(layer, x, y, z, x + 1, y, z);
                engine.scheduleLightingUpdate(layer, x, y - 1, z, x, y, z);
            }
            live.clear();
            data.writeInt(boxes.size());
            for (Object box : boxes) {
                if (!live.add(box)) throw new AssertionError("shared live lighting box");
                if (!identities.add(box)) reused++;
                data.writeUTF(Scenario.field(box, "layer").toString());
                for (String name : new String[] {"minX", "minY", "minZ", "maxX", "maxY", "maxZ"})
                    data.writeInt((int) Scenario.field(box, name));
            }
            while (engine.updatingLighting()) {}
            if (!boxes.isEmpty()) throw new AssertionError("lighting backlog");
        }
        System.out.println("AUDIT recycled light updates=" + reused);
        report("lighting");
    }

    void particles(Minecraft minecraft) throws Exception {
        var engine = minecraft.particleEngine;
        engine.setWorld(minecraft.currentWorld);
        ((Random) Scenario.field(engine, "rand")).setSeed(455L);
        List<Integer> events = new ArrayList<>();
        class TestParticle extends Particle {
            final int id;
            int remaining;

            TestParticle(int id) {
                super(minecraft.currentWorld, 0, 20, 0, 0, 0, 0);
                this.id = id;
                remaining = 1 + id % 8;
            }

            public int getParticleTexture() {
                return id & 1;
            }

            public void init() {
                events.add(~id);
            }

            public void tick() {
                events.add(id);
                if (id < 2048 && remaining == 1 && id % 11 == 0) engine.add(new TestParticle(id + 2049));
                removed = --remaining == 0;
            }
        }
        for (int i = 0; i < 2048; i++) engine.add(new TestParticle(i));
        for (int i = 0; i < 20; i++) {
            engine.tick();
            for (var layer : (List<?>[]) Scenario.field(engine, "particles")) {
                data.writeInt(layer.size());
                for (Object particle : layer) data.writeInt(((TestParticle) particle).id);
                if (i == 19 && !layer.isEmpty()) throw new AssertionError("particle leak");
            }
        }
        for (int id : events) data.writeInt(id);
        report("particles-" + events.size());
    }

    void columns(Minecraft minecraft) throws Exception {
        Random rng = new Random(174110);
        for (int k = 0; k < 80; ++k) {
            var chunk = new Chunk(minecraft.currentWorld, new ChunkPos(-3, k));
            for (int i = 0; i < 16; ++i) {
                var section = chunk.getSection(i);
                if ((k + i) % 3 == 0) {
                    section.lightData = new byte[4096];
                    rng.nextBytes(section.lightData);
                }
                if (k == 0 || rng.nextBoolean()) continue;
                section.blocks = new short[4096];
                for (int j = 0; j < k * 3; j++) {
                    section.blocks[rng.nextInt(4096)] = (short) (rng.nextInt(256) | 0xc000);
                }
            }
            chunk.recalcHeightmapAndLightmap();
            data.writeInt(chunk.averageBlockHeight);
            data.writeBoolean(chunk.isModified);
            for (short h : chunk.heightMap) data.writeShort(h);
            for (int i = 0; i < 16; ++i) {
                byte[] light = chunk.getSection(i).lightData;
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
            for (int n : new int[] {8193, 17, 65536, 1211}) {
                try (var out = f.getChunkDataOutputStream(31, 1)) {
                    for (int i = 0; i < n; ++i) out.writeInt(i * n);
                }
                try (var in = f.getChunkDataInputStream(31, 1)) {
                    for (int i = 0; i < n; ++i) if (in.readInt() != i * n) throw new AssertionError("region");
                    if (in.read() != -1) throw new AssertionError("trailing region data");
                }
            }
        } finally {
            f.close();
        }
        Random rng = new Random(378422L);
        Map<Integer, byte[]> saved = new TreeMap<>();
        for (int wave = 0; wave < 4; wave++) {
            f = new RegionFile(path);
            try {
                for (int j = 0; j < 80; j++) {
                    int slot = (j * 777) & 1023;
                    if (wave > 0 && rng.nextBoolean()) continue;
                    byte[] payload = new byte[rng.nextInt(24576) + 1];
                    rng.nextBytes(payload);
                    try (var out = f.getChunkDataOutputStream(slot & 31, slot >> 5)) {
                        out.write(payload);
                    }
                    saved.put(slot, payload);
                }
                data.writeInt(f.getSizeDeltaBytes());
                for (int slot = 0; slot < 1024; slot++) data.writeBoolean(f.chunkExists(slot & 31, slot >> 5));
                for (var entry : saved.entrySet()) {
                    int slot = entry.getKey();
                    try (var input = f.getChunkDataInputStream(slot & 31, slot >> 5)) {
                        if (!Arrays.equals(entry.getValue(), input.readAllBytes()))
                            throw new AssertionError("reopened region " + slot);
                    }
                }
            } finally {
                f.close();
            }
        }
        byte[] bytes = Files.readAllBytes(path.toPath());
        Arrays.fill(bytes, 4096, 8192, (byte) 0); // timestamps only
        digest.update(bytes);
        report("region");
    }

    void guide() throws Exception {
        GuidebookSections.init();
        var recipes = Registries.RECIPES.getAllCraftingRecipes();
        var index = new IdentityHashMap<Object, Integer>();
        for (int i = 0; i < recipes.size(); i++) index.put(recipes.get(i), i);
        var manager = new GuidebookPageManager();
        int count = 0;
        var original = GuidebookPageManager.searchQuery;
        try {
            for (String text : new String[] {
                "",
                "stone",
                "s",
                "st",
                "u:iron",
                "r:wood",
                "#planks",
                "@minecraft",
                "brick!",
                "not-in-catalog",
                "stone",
                ""
            }) {
                GuidebookPageManager.searchQuery = text.isEmpty() ? null : SearchQuery.resolve(text);
                manager.updatePages();
                for (var section : GuidebookSections.getSectionList()) data.writeInt(manager.getSectionIndex(section));
                for (var page : manager.getPages()) {
                    data.writeInt(manager.getPageIndex(page));
                    data.writeUTF(page.getClass().getName());
                    if (!(page instanceof RecipePageCrafting crafting)) continue;
                    count++;
                    data.writeInt(crafting.recipes.size());
                    for (var recipe : crafting.recipes) {
                        if (recipe instanceof RecipeEntryCraftingGroup group) {
                            data.writeInt(group.variants.size());
                            for (var item : group.variants) data.writeInt(index.get(item));
                        } else {
                            data.writeInt(-1);
                            data.writeInt(index.get(recipe));
                        }
                    }
                    data.writeInt(crafting.slots.size());
                    for (var slot : crafting.slots) {
                        data.writeInt(slot.x);
                        data.writeInt(slot.y);
                        data.writeBoolean(slot.isOutput);
                    }
                }
            }
            // Exercise changed group keys, duplicate members and reordered members.
            var group = GuidebookSectionCrafting.class.getDeclaredMethod("consolidateGroups", List.class);
            group.setAccessible(true);
            var sample = new ArrayList<>(recipes.subList(0, 16));
            var first = sample.get(0);
            var saved = first.consolidationGroup;
            try {
                sample.add(first);
                for (String key : new String[] {"probe", null, "probe", saved}) {
                    first.consolidationGroup = key;
                    Collections.reverse(sample);
                    for (var recipe : (List<?>) group.invoke(null, sample)) {
                        if (recipe instanceof RecipeEntryCraftingGroup set) {
                            data.writeInt(set.variants.size());
                            for (var item : set.variants) data.writeInt(index.get(item));
                        } else data.writeInt(index.get(recipe));
                    }
                }
            } finally {
                first.consolidationGroup = saved;
            }
        } finally {
            GuidebookPageManager.searchQuery = original;
        }
        if (count == 0) throw new AssertionError("empty guide");
        report("guide-" + count);
    }

    void recipes() throws Exception {
        var registry = Registries.RECIPES;
        var recipes = registry.getAllCraftingRecipes();
        int cases = 0;
        var index = new IdentityHashMap<Object, Integer>();
        for (int i = 0; i < recipes.size(); i++) index.put(recipes.get(i), i);
        for (var entry : recipes) {
            RecipeSymbol[] symbols;
            int width;
            if (entry instanceof RecipeEntryCraftingShaped shaped) {
                symbols = shaped.getInput();
                width = shaped.recipeWidth;
            } else if (entry instanceof RecipeEntryCraftingShapeless shapeless) {
                symbols = shapeless.getInput().toArray(new RecipeSymbol[0]);
                width = 3;
            } else continue;
            if (symbols == null || width == 0) continue;
            for (int variant = 0; variant < 4; variant++) {
                int size = variant == 3 ? 2 : 3;
                var grid = new ContainerCrafting(null, size, size);
                var slots = (ItemStack[]) Scenario.field(grid, "items");
                for (int i = 0; i < symbols.length; i++) {
                    if (symbols[i] == null) continue;
                    int x = variant == 1 ? width - 1 - i % width : i % width;
                    int y = i / width;
                    if (x >= size || y >= size) continue;
                    var options = symbols[i].resolve();
                    if (options == null || options.isEmpty()) continue;
                    var stack = options.get(variant % options.size()).copy();
                    if (stack.getMetadata() == -1) stack.setMetadata(variant % 2);
                    if (variant == 2) stack.setCustomName("Fixture");
                    slots[y * size + x] = stack;
                }
                if (variant == 2) slots[0] = new ItemStack(Items.DIAMOND);
                var match = registry.findMatchingCraftingRecipe(grid);
                data.writeInt(index.getOrDefault(match, -1));
                var result = match == null ? null : match.getCraftingResult(grid);
                data.writeInt(result == null ? -1 : result.itemID);
                if (result != null) {
                    data.writeInt(result.stackSize);
                    data.writeInt(result.getMetadata());
                }
                cases++;
            }
        }
        if (cases < 1000) throw new AssertionError("too few recipe checks");
        report("craft-" + cases);
    }

    void entities(Minecraft minecraft) throws Exception {
        var w = minecraft.currentWorld;
        var items = new ArrayList<EntityItem>();
        for (int x = -3; x <= 3; x++)
            for (int z = 3; z >= -3; z--) {
                var chunk = w.getChunkFromChunkCoords(x, z);
                for (int j = 0; j < 3; j++) {
                    var item = new EntityItem(w, x * 16 + j + 0.25, 8 + j, z * 16 + 4, new ItemStack(Items.DIAMOND));
                    if (!chunk.addEntity(item)) throw new AssertionError("test item");
                    items.add(item);
                }
            }
        var ids = new IdentityHashMap<EntityItem, Integer>();
        for (int i = 0; i < items.size(); ++i) ids.put(items.get(i), i);
        for (double cx : new double[] {-47.5, -0.25, 8.5, 100.5}) {
            for (double r : new double[] {8, 16, 24, 50, 128}) {
                var found = w.getEntitiesWithinRadius(EntityItem.class, cx, 8, 2, r);
                data.writeInt(found.size());
                for (var item : found) data.writeInt(ids.getOrDefault(item, -1));
            }
        }
        for (var item : items)
            w.getChunkFromChunkCoords(item.chunkCoordX, item.chunkCoordZ).removeEntity(item);
        report("entities");
    }

    void reads(Minecraft minecraft) throws Exception {
        var names = new Int2ObjectArrayMap<String>();
        names.put(0, "minecraft:overworld.plains");
        names.put(2, "not-present");
        names.put(4, "minecraft:overworld.forest");
        for (int version : new int[] {2, 3}) {
            var tag = new CompoundTag();
            var sections = new ListTag();
            tag.putList("Sections", sections);
            var section = new CompoundTag();
            sections.addTag(section);
            section.putInt("yPos", 3);
            byte[] bytes = new byte[512];
            for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) ((i / 13) % 7 - 2);
            section.putByteArray("BiomeMap", bytes);
            ChunkReader reader = version == 2 ? new ChunkReaderVersion2(tag) : new ChunkReaderVersion3(tag);
            digest.update(reader.getBiomeMap(3, names));
            digest.update(reader.getBiomeMap(4, names));
        }
        File root = new File("region-check");
        var region = RegionFileCache.loadRegionFileFromCoords(root, -1, 1);
        if (region != RegionFileCache.loadRegionFileFromCoords(root, -2, 2))
            throw new AssertionError("region identity");
        if (region == RegionFileCache.loadRegionFileFromCoords(root, 0, 1)) throw new AssertionError("stale region");
        RegionFileCache.flushCache();
        if (region == RegionFileCache.loadRegionFileFromCoords(root, -1, 1)) throw new AssertionError("closed region");
        // No portal may be generated by a lookup in an empty flat world.
        if (new PortalHandler()
                .attemptToTeleportToClosestPortal(
                        minecraft.currentWorld, minecraft.thePlayer, null, Dimension.OVERWORLD, Dimension.NETHER))
            throw new AssertionError("unexpected portal");
        report("readers");
    }

    void uploads(Minecraft minecraft) throws Exception {
        var light = minecraft.worldRenderer.lightmapHelper;
        var buf = BufferUtils.createByteBuffer(1024);
        int[] values = new int[256];
        for (int step : new int[] {0, 0, 1, 1, 2, 0}) {
            values[255] = 0x00334455 + step;
            light.setLightmapTextureData(values);
            buf.clear();
            GL41.glGetTexImage(GL41.GL_TEXTURE_2D, 0, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, buf);
            digest.update(buf);
        }
        var atlas = TextureRegistry.worldAtlas;
        var icon = atlas.iconMap.values().stream()
                .filter(i -> i.width == 16 && i.height == 16)
                .min(Comparator.comparing(i -> i.namespaceId.toString()))
                .orElseThrow();
        var anim = new DynamicTexture(icon) {
            public void postInit() {}

            public void update() {}
        };
        anim.initTexture();
        IconCoordinate inset = new IconCoordinate(atlas, icon.namespaceId);
        inset.iconX = icon.iconX + 4;
        inset.iconY = icon.iconY + 4;
        inset.setDimension(8, 8);
        var patch = new DynamicTexture(inset) {
            public void postInit() {}

            public void update() {}
        };
        patch.initTexture();
        int iteration = 0;
        for (int step : new int[] {0, 0, 1, 2, 2, 0}) {
            for (int layer = 0; layer < atlas.layerCount; layer++) {
                var pixels = anim.getImageData(layer);
                new Random(31L * step + layer).nextBytes(pixels);
            }
            if (++iteration == 2) minecraft.textureManager.updateDynamicTexture(patch);
            minecraft.textureManager.updateDynamicTexture(anim);
            for (int layer = 0; layer < atlas.layerCount; layer++) {
                atlas.bind(atlas.idToLayerMap.get(layer));
                int max = Math.min(4, GL41.glGetTexParameteri(GL41.GL_TEXTURE_2D, GL41.GL_TEXTURE_MAX_LEVEL));
                for (int level = 0; level <= max; level++) {
                    int width = GL41.glGetTexLevelParameteri(GL41.GL_TEXTURE_2D, level, GL41.GL_TEXTURE_WIDTH);
                    int height = GL41.glGetTexLevelParameteri(GL41.GL_TEXTURE_2D, level, GL41.GL_TEXTURE_HEIGHT);
                    if (width == 0 || height == 0) break;
                    int needed = width * height * 4;
                    if (buf.capacity() < needed) buf = BufferUtils.createByteBuffer(needed);
                    buf.clear().limit(needed);
                    GL41.glGetTexImage(GL41.GL_TEXTURE_2D, level, GL41.GL_RGBA, GL41.GL_UNSIGNED_BYTE, buf);
                    for (int y = 0; y < (16 >> level); ++y) {
                        int offset = (((icon.iconY >> level) + y) * width + (icon.iconX >> level)) * 4;
                        digest.update(buf.slice(offset, 64 >> level));
                    }
                }
            }
        }
        report("uploads");
    }

    void spawning(Minecraft minecraft) throws Exception {
        var positions = SpawnerMobs.class.getDeclaredField("ELIGIBLE_CHUNKS_FOR_SPAWNING");
        positions.setAccessible(true);
        var calls = new ArrayList<String>();
        var config = new SpawnerConfig() {
            @Override
            public boolean canMobSpawn(NamespaceID key) {
                calls.add(key.toString());
                return false;
            }
        };
        double previous = minecraft.thePlayer.x;
        minecraft.currentWorld.rand.setSeed(7615231L);
        try {
            for (double position : new double[] {8.5, 8.5, -0.01, -48.5, -60, 49, 8.5, 8.5}) {
                minecraft.thePlayer.x = position;
                int n = SpawnerMobs.performSpawning(minecraft.currentWorld, config);
                if (n != 0) throw new AssertionError("spawning override");
                for (Object item : (Set<?>) positions.get(null)) {
                    ChunkPos cell = (ChunkPos) item;
                    data.writeInt(cell.x);
                    data.writeInt(cell.z);
                }
                data.writeLong(minecraft.currentWorld.rand.nextLong());
            }
        } finally {
            minecraft.thePlayer.x = previous;
        }
        if (calls.isEmpty()) throw new AssertionError("no spawn candidates");
        for (String name : calls) data.writeUTF(name);
        report("spawning-" + calls.size());
    }

    void saveBarrier(Minecraft minecraft) throws Exception {
        var w = minecraft.currentWorld;
        var root = Files.createDirectory(Path.of("save-barrier")).toFile();
        var loader = new ChunkLoaderRegionAsync(root);
        var lock = (Lock) Scenario.field(loader, "lockChunksToSave");
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            lock.lock();
            try {
                held.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("fixture lock timeout");
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            } finally {
                lock.unlock();
            }
        });
        worker.start();
        try {
            if (!held.await(10, TimeUnit.SECONDS)) throw new AssertionError();
            boolean busy = loader.isSaving();
            System.out.println("AUDIT empty queue with writer locked, busy=" + busy);
            if (FabricLoader.getInstance().isModLoaded("btaoptimisations") && !busy)
                throw new AssertionError("unprotected last write");
        } finally {
            release.countDown();
            worker.join();
        }
        Random rng = new Random(256);
        var written = new ArrayList<Chunk>();
        for (int i = 0; i < 12; ++i) {
            var chunk = new Chunk(w, new ChunkPos(i - 7, 31 + i));
            chunk.isTerrainPopulated = true;
            for (int y = 0; y < 16; ++y) {
                var section = chunk.getSection(y);
                section.blocks = new short[4096];
                for (int k = 0; k < 4096; k++) section.blocks[k] = (short) (rng.nextBoolean() ? Blocks.STONE.id() : 0);
                section.lightData = new byte[4096];
                rng.nextBytes(section.lightData);
                Arrays.fill(section.biome, (byte) -1);
            }
            chunk.recalcHeightmapOnly();
            written.add(chunk);
            loader.saveChunk(w, chunk);
        }
        long limit = System.nanoTime() + 20_000_000_000L;
        while (loader.isSaving()) {
            if (System.nanoTime() > limit) throw new AssertionError("save backlog");
            Thread.sleep(1);
        }
        // A control may report idle before its last write. Take its actual lock before reading.
        lock.lock();
        try {
            for (var original : written) {
                var copy = loader.loadChunk(w, original.pos.x, original.pos.z);
                if (copy == null || !Arrays.equals(copy.heightMap, original.heightMap))
                    throw new AssertionError("missing region chunk");
                for (int i = 0; i < 16; i++) {
                    var actual = copy.getSection(i);
                    var prior = original.getSection(i);
                    if (!Arrays.equals(actual.blocks, prior.blocks)
                            || !Arrays.equals(actual.lightData, prior.lightData))
                        throw new AssertionError("section round trip");
                    for (short id : actual.blocks) data.writeShort(id);
                    digest.update(actual.lightData);
                }
            }
        } finally {
            lock.unlock();
        }
        report("saves-12");
    }

    static void reopen(Minecraft minecraft) throws Exception {
        for (int i = 0; i < 3; i++) {
            var cell = new TilePos(8, 213, 8);
            var block = i == 1 ? Blocks.BASALT : Blocks.STONE;
            if (!minecraft.currentWorld.setBlockTypeNotify(cell, block))
                throw new AssertionError("sentinel write failed");
            var provider = minecraft.currentWorld.getChunkProvider();
            var worker = (ChunkProviderThreaded.ChunkGenThread) Scenario.field(provider, "genThread");
            // Cover sleeping, active and rapid re-entry. These requests are deliberately
            // outside the resident area and never published into a live world.
            if (i != 0) for (int k = 0; k < 48; k++) worker.queueChunk(new ChunkPos(-125 - i, 160 + k));
            long start = System.nanoTime();
            minecraft.changeWorld(null);
            long closed = System.nanoTime();
            var prepared = (Map<?, ?>) Scenario.field(provider, "preparedUndecoratedChunks");
            int retained;
            synchronized (prepared) {
                retained = prepared.size();
            }
            var queue = (List<?>) Scenario.field(worker, "chunkQueueSet");
            int pending;
            synchronized (queue) {
                pending = queue.size();
            }
            System.out.println(
                    "CLOSE workerAlive=" + worker.isAlive() + " prepared=" + retained + " pending=" + pending);
            if (FabricLoader.getInstance().isModLoaded("btaoptimisations")
                    && (worker.isAlive() || retained != 0 || pending != 0))
                throw new AssertionError("worker survived close");
            minecraft.playerController = new PlayerControllerSP(minecraft);
            minecraft.startWorld("Trial");
            minecraft.displayScreen(null);
            if (minecraft.currentWorld.getBlockType(cell) != block) throw new AssertionError("missing sentinel");
            System.out.println("REOPEN " + i + " " + (closed - start) + " " + (System.nanoTime() - closed));
        }
    }

    void collision(Minecraft minecraft) throws Exception {
        var rng = new Random(329713);
        var pos = new TilePos();
        var out = new ArrayList<AABBdc>();
        var types = List.of(
                Blocks.STONE,
                Blocks.DIRT,
                Blocks.BEDROCK,
                Blocks.GRASS,
                Blocks.BASALT,
                Blocks.SLAB_COBBLE_STONE,
                Blocks.GLASS,
                Blocks.AIR);
        for (int i = 0; i < 20000; i++) {
            int x = rng.nextInt(32) - 16, y = rng.nextInt(8), z = rng.nextInt(32) - 16;
            pos.set(x, y, z);
            double d = switch (i % 5) {
                case 0 -> 1;
                case 1 -> -1;
                case 2 -> Math.nextDown(1.0);
                case 3 -> Math.nextUp(1.0);
                default -> rng.nextDouble() * 4 - 2;
            };
            var sweep = new AABBd(x + d, y, z, x + d + 1, y + 1, z + 1);
            out.clear();
            types.get((i / 5) % types.size()).getCollisionAABBs(minecraft.currentWorld, pos, sweep, out);
            data.writeInt(out.size());
            for (var b : out) {
                data.writeDouble(b.minX());
                data.writeDouble(b.minY());
                data.writeDouble(b.minZ());
                data.writeDouble(b.maxX());
                data.writeDouble(b.maxY());
                data.writeDouble(b.maxZ());
            }
        }
        report("collision-20000");
    }

    void bands(Minecraft minecraft) throws Exception {
        Chunk sample = new Chunk(minecraft.currentWorld, new ChunkPos(1024, -1024));
        Method mask = null;
        if (FabricLoader.getInstance().isModLoaded("btaoptimisations")
                && !FabricLoader.getInstance().isModLoaded("halplibe"))
            mask = sample.getClass().getMethod("btaopt$bands");
        int ticking = Blocks.GRASS.id();
        if (!Blocks.shouldTick[ticking]) throw new AssertionError("grass tick flag");
        sample.onLoad();
        try {
            if (mask != null && (long) mask.invoke(sample) != 0) throw new AssertionError("empty bands");
            for (int i = 0; i < 64; ++i) {
                int band = i * 23 & 63;
                var section = sample.getSection(band >> 2);
                var pos = new ChunkSectionTilePos(13, (band & 3) * 4, 2);
                section.setBlockId(pos, ticking);
                if (mask != null && ((long) mask.invoke(sample) & (1L << band)) == 0)
                    throw new AssertionError("missed band " + band);
                data.writeInt(section.getBlockId(pos));
                section.setBlockId(pos, 0);
            }
            sample.onUnload();
            sample.onLoad();
            if (mask != null && (long) mask.invoke(sample) != 0) throw new AssertionError("reseed");
            for (int i = 0; i < 16; i++) {
                byte[] packet = {1, (byte) (ticking >>> 8), (byte) ticking, 0, 0, 0};
                var section = sample.getSection(i);
                int consumed = section.setChunkSectionData(packet, 3, 15, 9, 4, 16, 10, 0);
                if (mask != null && ((long) mask.invoke(sample) >>> (4 * i) & 15L) != 15L)
                    throw new AssertionError("bulk invalidation");
                data.writeInt(consumed);
                data.writeInt(section.getBlockId(new ChunkSectionTilePos(3, 15, 9)));
            }
        } finally {
            sample.onUnload();
        }
        report("bands");
    }

    void blockTables() throws Exception {
        for (int i = 0; i < Blocks.blocksList.length; i++) {
            data.writeBoolean(Blocks.solid[i]);
            data.writeInt(Blocks.lightBlock[i]);
            data.writeBoolean(Blocks.translucent[i]);
            data.writeBoolean(Blocks.isEntityTile[i]);
            data.writeInt(Blocks.lightEmission[i]);
            data.writeBoolean(Blocks.shouldTick[i]);
        }
        report("tables-" + Blocks.blocksList.length);
    }

    void climate() throws Exception {
        var map = BiomeProviderOverworld.class.getDeclaredField("brm");
        map.setAccessible(true);
        var lookup = Scenario.field(map.get(null), "lookup");
        byte[] cells = (byte[]) Scenario.field(lookup, "lookup");
        if (cells.length != 6250000) throw new AssertionError("biome table");
        digest.update(cells);
        report("biomes");
    }

    void sound() throws Exception {
        var events = SoundRepository.SOUNDS.getAllEvents();
        int count = 0;
        for (var event : events)
            for (var entry : event.getEntryBag().getEntries()) {
                File file = (File) Scenario.field(entry, "file");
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
        var test = new SoundEntry(
                event,
                Minecraft.getMinecraft().texturePackList.getDefaultTexturePack(),
                "test.ogg",
                null,
                null,
                1,
                1,
                1,
                16,
                false,
                false,
                SoundEntry.Type.FILE);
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
            int x = rng.nextInt(18) - 1, y = rng.nextInt(260) - 2, z = rng.nextInt(18) - 1;
            result.setBlock(x, y, z, rng.nextBoolean() ? Blocks.STONE.id() : Blocks.AIR.id());
            data.writeInt(result.getBlock(x, y, z));
        }
        for (int i = 0; i < 16; ++i) for (short id : result.getSectionBlocks(i)) data.writeShort(id);
        report("terrain");
    }

    static void audit(Minecraft minecraft, List<?> queue) throws Exception {
        var slots = (ChunkRenderer[]) Scenario.field(minecraft.renderGlobal, "chunkRenderers");
        var expected = Collections.newSetFromMap(new IdentityHashMap<>());
        expected.addAll(queue);
        BitSet candidates = null;
        for (var field : minecraft.renderGlobal.getClass().getDeclaredFields()) {
            if (field.getType() == BitSet.class && field.getName().contains("candidates")) {
                field.setAccessible(true);
                candidates = (BitSet) field.get(minecraft.renderGlobal);
            }
        }
        for (int i = 0; i < slots.length; ++i) {
            if (candidates != null && candidates.get(i) == slots[i].isEmpty())
                throw new AssertionError("cull index " + i);
            if (queue.contains(slots[i]) != expected.contains(slots[i])) throw new AssertionError("dirty index " + i);
        }
    }

    static void edits(Minecraft minecraft, int frame) {
        var w = minecraft.currentWorld;
        // Touch unallocated sections above a negative seam, then remove their last blocks.
        if (frame == 40 || frame == 70) {
            for (int x = -2; x <= 2; ++x)
                for (int z = 14; z <= 18; ++z) {
                    var pos = new TilePos(x, 32, z);
                    var block = frame == 70 ? Blocks.AIR : (x == 0 ? Blocks.GLOWSTONE : Blocks.GLASS);
                    if (!w.setBlockTypeNotify(pos, block)) throw new AssertionError("edit rejected " + pos);
                }
        }
        if (frame == 85 || frame == 110) {
            int x = frame == 85 ? -8 : 8;
            minecraft.thePlayer.moveTo(x + 0.5, 7, 8.5, frame == 85 ? 180 : 0, 20);
            minecraft.renderGlobal.resortChunks(x, 7, 8);
        }
        if (frame == 130) minecraft.renderGlobal.allChanged();
    }

    // Same final-frame preparation as the visual oracle. No benchmark runs these steps.
    static void settle(Minecraft minecraft) {
        minecraft.currentWorld.setWorldTime(0);
        minecraft.currentWorld.updateSkyBrightness();
        minecraft.currentWorld.updateSeasonAndLight();
        for (int i = 0; i < 300; i++) {
            minecraft.worldRenderer.fogManager.updateBrightness();
            minecraft.ppm.tick();
        }
        minecraft.guiToasts = new GuiElementToastsHud(minecraft);
        Debug.push("root");
        try {
            minecraft.renderer.beginRenderGame(1.0f);
            minecraft.ppm.render(1.0f);
            minecraft.worldRenderer.updateCameraAndRender(1.0f);
            minecraft.renderer.endRenderGame(1.0f);
        } finally {
            Debug.pop();
        }
        GL41.glFinish();
        GL41.glBindFramebuffer(GL41.GL_READ_FRAMEBUFFER, 0);
        GL41.glReadBuffer(GL41.GL_BACK);
    }

    private static void stale(Minecraft minecraft, List<ChunkSection> sections, int cx) throws Exception {
        if (!FabricLoader.getInstance().isModLoaded("btaoptimisations")) return;
        var type = Class.forName("dev.kxnar.bta.mesh.SectionJob");
        var prepare = type.getMethod("prepare", World.class, ChunkCache.class, TilePos.class, long.class, int.class);
        var valid = type.getMethod("valid", World.class, TilePos.class, long.class);
        var w = minecraft.currentWorld;
        var origin = new TilePos(cx * 16, 96, -16);
        var cache = new ChunkCache(w, new TilePos(origin).sub(1, 1, 1), new TilePos(origin).add(17, 17, 17), true);
        var center = sections.get(13);
        var west = sections.get(4);
        String renderer = System.getProperty("btaopt.renderer");
        boolean batch = renderer != null
                && (renderer.equals("vulkan")
                        || renderer.equals("direct")
                        || (boolean) Class.forName("dev.kxnar.bta.mesh.ResidentTerrain")
                                .getMethod("running")
                                .invoke(null));
        for (int change = 0; change < 7; change++) {
            Object pending = batch
                    ? type.getMethod("speculate", World.class, TilePos.class, long.class)
                            .invoke(null, w, origin, 11L)
                    : null;
            if (batch && pending == null) throw new AssertionError("no speculative snapshot");
            Object job = prepare.invoke(null, w, cache, origin, 11L, 2097152);
            if (job == null) throw new AssertionError("mesh capture inactive");
            var ao = GameSettings.AMBIENT_OCCLUSION;
            var original = ao.value;
            var current = new TilePos(origin);
            try {
                if (change == 0) center.blocks[123] ^= 1;
                if (change == 1) west.lightData[15] ^= 0x40;
                if (change == 2) ao.value = !original;
                if (change == 3) current.x += 16;
                if (change == 4) type.getMethod("invalidate").invoke(null);
                if ((boolean) valid.invoke(job, change == 5 ? null : w, current, change == 6 ? 12L : 11L))
                    throw new AssertionError("stale result accepted " + change);
                if (batch) {
                    var resolve = type.getDeclaredMethod("resolve", ChunkCache.class, int.class);
                    resolve.setAccessible(true);
                    if ((boolean) resolve.invoke(pending, cache, 2097152)
                            && (boolean)
                                    valid.invoke(pending, change == 5 ? null : w, current, change == 6 ? 12L : 11L))
                        throw new AssertionError("stale queued result " + change);
                }
            } finally {
                if (change == 0) center.blocks[123] ^= 1;
                if (change == 1) west.lightData[15] ^= 0x40;
                ao.value = original;
            }
        }
        if (batch) System.out.println("AUDIT rejected stale queued snapshots=7");
        System.out.println("AUDIT rejected stale snapshots=7");
    }

    static byte[] readVertices(VertexBuffer.Entry<?> entry, ByteBuffer buf) {
        if (entry == null) return new byte[0];
        byte[] bytes = new byte[Math.toIntExact(entry.size)];
        for (int offset = 0; offset < bytes.length; offset += buf.capacity()) {
            buf.clear().limit(Math.min(buf.capacity(), bytes.length - offset));
            GL41.glGetBufferSubData(GL41.GL_ARRAY_BUFFER, entry.position + offset, buf);
            buf.get(bytes, offset, buf.remaining());
        }
        return bytes;
    }

    void meshes(Minecraft minecraft) throws Exception {
        var renderer = (TerrainRendererMultiDraw) minecraft.terrainRenderer;
        var world = minecraft.currentWorld;
        var oldAO = GameSettings.AMBIENT_OCCLUSION.value;
        var rng = new Random(134513L);
        int previous = GL41.glGetInteger(GL41.GL_ARRAY_BUFFER_BINDING);
        System.out.println("FIXTURE OpenGL43=" + GL.getCapabilities().OpenGL43);
        int[] materials = {Blocks.STONE.id(), Blocks.BASALT.id(), Blocks.GRANITE.id(), Blocks.DIRT.id()};
        var buf = BufferUtils.createByteBuffer(131072);
        int count = 0;
        try {
            for (int cx : new int[] {-1, 0}) {
                var chunkRenderer = (ChunkRendererMultiDraw)
                        renderer.createChunkRenderer(world, new ObjectArrayList<>(), cx * 16, 96, -16, 16);
                // An ordinary subclass uses BTA's complete synchronous traversal. Both renderers
                // share the same live model objects, including their per-JVM HashMap face order.
                var reference =
                        new ChunkRendererMultiDraw(renderer, world, new ObjectArrayList<>(), cx * 16, 96, -16, 16) {};
                List<ChunkSection> sections = new ArrayList<>();
                List<short[]> old = new ArrayList<>();
                List<byte[]> lights = new ArrayList<>();
                for (int dx = -1; dx <= 1; dx++)
                    for (int dz = -1; dz <= 1; dz++)
                        for (int dy = -1; dy <= 1; dy++) {
                            var section = world.getChunkFromChunkCoords(cx + dx, -1 + dz)
                                    .getSection(6 + dy);
                            sections.add(section);
                            old.add(section.blocks);
                            lights.add(section.lightData);
                        }
                try {
                    for (int pass = 0; pass < 24; pass++) {
                        GameSettings.AMBIENT_OCCLUSION.value = (pass & 1) == 0;
                        for (var section : sections) {
                            section.blocks = new short[4096];
                            section.lightData = new byte[4096];
                            rng.nextBytes(section.lightData);
                            for (int cell = 0; cell < 4096; cell++) {
                                if (rng.nextInt(100) < (pass < 2 ? 100 : 4 + pass * 4))
                                    section.blocks[cell] = (short) (materials[rng.nextInt(materials.length)] | 0x4000);
                            }
                        }
                        if (pass == 6) stale(minecraft, sections, cx);
                        if (pass == 14 || pass == 15) {
                            // East slice of a west neighbour. The centre remains ordinary cubes.
                            sections.get(4).blocks[15 + 16 * 7 + 256 * 6] = (short) Blocks.GRASS.id();
                        }
                        if (pass == 22) sections.get(13).blocks[10] = (short) Blocks.GLASS.id();
                        if (pass == 23) sections.get(13).blocks[55] = (short) Blocks.FLUID_WATER_STILL.id();
                        chunkRenderer.reset();
                        chunkRenderer.setDirty(true);
                        boolean occupied = Boolean.getBoolean("btaopt.gpuUpload")
                                && GL.getCapabilities().OpenGL43
                                && (pass == 9 || pass == 17);
                        int reserved = 0;
                        if (occupied) {
                            reserved = GL41.glGenBuffers();
                            GL41.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, reserved);
                            GL41.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, 64, GL41.GL_STREAM_DRAW);
                        }
                        try {
                            if (!chunkRenderer.rebuild(true)) throw new AssertionError("mesh failed");
                            if (occupied && GL41.glGetInteger(GL43.GL_SHADER_STORAGE_BUFFER_BINDING) != reserved)
                                throw new AssertionError("overwrote reserved shader buffer");
                        } finally {
                            if (occupied) {
                                GL41.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
                                GL41.glDeleteBuffers(reserved);
                            }
                        }
                        reference.reset();
                        reference.setDirty(true);
                        if (!reference.rebuild(true) || reference.emptyBitSet != chunkRenderer.emptyBitSet)
                            throw new AssertionError("reference pass mismatch");
                        data.writeByte(chunkRenderer.emptyBitSet);
                        GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, renderer.vertexBuffer.getVbo());
                        for (int layer = 0; layer < 2; layer++) {
                            var bytes = readVertices(chunkRenderer.renderListEntries[layer], buf);
                            var expected = readVertices(reference.renderListEntries[layer], buf);
                            int diff = Arrays.mismatch(bytes, expected);
                            if (diff != -1 || bytes.length % 168 != 0)
                                throw new AssertionError(
                                        "ordered GPU mismatch case " + count + " pass " + layer + " byte " + diff);
                            data.writeInt(bytes.length);
                            // Compare cross-process face membership in addition to the strict
                            // byte-for-byte test above. Never reorder the uploaded vertices.
                            if (Boolean.getBoolean("fixture.orderedMeshes")) digest.update(bytes);
                            else {
                                byte[][] quads = new byte[bytes.length / 168][];
                                for (int q = 0; q < quads.length; q++)
                                    quads[q] = Arrays.copyOfRange(bytes, q * 168, (q + 1) * 168);
                                Arrays.sort(quads, Arrays::compareUnsigned);
                                for (byte[] quad : quads) digest.update(quad);
                            }
                        }
                        count++;
                    }
                } finally {
                    reference.delete();
                    chunkRenderer.delete();
                    for (int i = 0; i < sections.size(); i++) {
                        sections.get(i).blocks = old.get(i);
                        sections.get(i).lightData = lights.get(i);
                    }
                }
            }
        } finally {
            GameSettings.AMBIENT_OCCLUSION.value = oldAO;
            GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, previous);
        }
        System.out.println("AUDIT ordered GPU comparisons=" + count + " crossJvmOrder="
                + Boolean.getBoolean("fixture.orderedMeshes"));
        report("meshes-" + count);
    }

    void scene(Minecraft minecraft) throws Exception {
        settle(minecraft);
        var renderers = (ChunkRenderer[]) Scenario.field(minecraft.renderGlobal, "chunkRenderers");
        var vertex = ((TerrainRendererMultiDraw) minecraft.terrainRenderer).vertexBuffer;
        int previous = GL41.glGetInteger(GL41.GL_ARRAY_BUFFER_BINDING);
        GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, vertex.getVbo());
        int meshes = 0;
        var buf = BufferUtils.createByteBuffer(65536);
        for (ChunkRenderer r : renderers) {
            if (r.isDirty()) throw new AssertionError("dirty renderer");
            var pos = (TilePos) Scenario.field(r, "pos");
            data.writeInt(pos.x);
            data.writeInt(pos.y);
            data.writeInt(pos.z);
            data.writeByte(r.emptyBitSet);
            for (var entry : ((ChunkRendererMultiDraw) r).renderListEntries) {
                data.writeLong(entry == null ? 0L : entry.size);
                if (entry == null) continue;
                meshes++;
                for (long offset = 0; offset < entry.size; offset += buf.capacity()) {
                    buf.clear().limit((int) Math.min(buf.capacity(), entry.size - offset));
                    GL41.glGetBufferSubData(GL41.GL_ARRAY_BUFFER, entry.position + offset, buf);
                    digest.update(buf);
                }
            }
        }
        GL41.glBindBuffer(GL41.GL_ARRAY_BUFFER, previous);
        if (meshes == 0) throw new AssertionError("no geometry");
        report("vbo-" + meshes);
        for (int x = -1; x <= 1; ++x)
            for (int z = -1; z <= 1; ++z) {
                var chunk = minecraft.currentWorld.getChunkFromChunkCoords(x, z);
                for (int i = 0; i < 16; ++i) {
                    var section = chunk.getSection(i);
                    if (section.lightData != null) digest.update(section.lightData);
                    if (section.blocks != null) for (short b : section.blocks) data.writeShort(b);
                }
            }
        report("seams");
        int width = minecraft.gameWindow.getWidthPixels(), height = minecraft.gameWindow.getHeightPixels();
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
