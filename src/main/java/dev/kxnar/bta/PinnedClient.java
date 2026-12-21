package dev.kxnar.bta;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.*;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.extensibility.*;

/** Prism merges the client with Beta, so check original class bytes, not the merged jar. */
public final class PinnedClient implements IMixinConfigPlugin {
    private boolean verified;
    private boolean knownStack;
    private static final Map<String, String> TESTED = Map.ofEntries(
            Map.entry("minecraft", "8.0.1"), Map.entry("fabricloader", "0.18.4-bta.11"),
            Map.entry("mixinextras", "0.5.0"), Map.entry("btaoptimisations", "0.1.0"),
            Map.entry("halplibe", "6.2.0+8.0.1"), Map.entry("modmenu", "5.0.2"),
            Map.entry("catalyst-core", "3.0.5"), Map.entry("betterwithbags", "1.0.5+8.0.1"),
            Map.entry("org_apache_commons_commons-lang3", "3.20.0"), Map.entry("legacyui", "2.1.0-8.0.1"),
            Map.entry("com_google_guava_guava", "33.0.0-jre"),
            Map.entry("optfixture", "1.0.0"), Map.entry("bta_timing", "0.2.0"));

    public void onLoad(String pkg) {
        try (InputStream file = getClass().getResourceAsStream("targets.properties")) {
            Properties pins = new Properties();
            pins.load(Objects.requireNonNull(file));
            List<String> paths = new ArrayList<>(pins.stringPropertyNames());
            int threads = Math.min(4, Math.max(1, Runtime.getRuntime().availableProcessors()));
            var failed = new java.util.concurrent.atomic.AtomicReference<String>();
            var error = new java.util.concurrent.atomic.AtomicReference<Exception>();
            if (threads == 1 || paths.size() < 16) {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                for (String path : paths) {
                    if (!verifyPin(path, pins.getProperty(path), digest)) {
                        failed.set(path);
                        break;
                    }
                }
            } else {
                var pool = java.util.concurrent.Executors.newFixedThreadPool(threads, r -> {
                    var t = new Thread(null, r, "BTA pin verify", 0L, false);
                    t.setDaemon(true);
                    return t;
                });
                try {
                    int chunk = (paths.size() + threads - 1) / threads;
                    List<java.util.concurrent.Future<?>> futures = new ArrayList<>(threads);
                    for (int s = 0; s < paths.size(); s += chunk) {
                        int from = s, to = Math.min(paths.size(), s + chunk);
                        futures.add(pool.submit(() -> {
                            try {
                                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                                for (int i = from; i < to && failed.get() == null && error.get() == null; i++) {
                                    String path = paths.get(i);
                                    if (!verifyPin(path, pins.getProperty(path), digest)) {
                                        failed.compareAndSet(null, path);
                                        return;
                                    }
                                }
                            } catch (Exception ex) {
                                error.compareAndSet(null, ex);
                            }
                        }));
                    }
                    for (var f : futures) f.get();
                } finally {
                    pool.shutdownNow();
                }
            }
            if (error.get() != null) throw error.get();
            if (failed.get() != null) {
                System.err.println("[BTA Optimisations] Unsupported " + failed.get() + ", disabling all patches");
                return;
            }
            knownStack = FabricLoader.getInstance().getAllMods().stream().allMatch(mod -> {
                var meta = mod.getMetadata();
                String id = meta.getId();
                String version = meta.getVersion().getFriendlyString();
                if (id.equals("org_apache_commons_commons-lang3") && version.equals("3.12.0")
                        && FabricLoader.getInstance().isModLoaded("legacyui")) return true;
                return id.equals("java") || version.equals(TESTED.get(id));
            });
            if (!knownStack) System.out.println("[BTA Optimisations] Unrecognised mod set, disabling all patches");
            verified = !pins.isEmpty();
            System.out.println("[BTA Optimisations] Verified " + pins.size() + " client classes");
        } catch (Exception e) {
            System.err.println("[BTA Optimisations] Cannot verify client, disabling all patches: " + e);
        }
    }

    private boolean verifyPin(String path, String expected, MessageDigest digest) throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/" + path)) {
            if (in == null) return false;
            digest.reset();
            return expected.equals(HexFormat.of().formatHex(digest.digest(in.readAllBytes())));
        }
    }

    public boolean shouldApplyMixin(String target, String mixin) {
        String name = mixin.substring(mixin.lastIndexOf('.') + 1);
        if (!knownStack) return false;
        if (name.startsWith("EntryMixin$") && (FabricLoader.getInstance().isModLoaded("halplibe")
                || Boolean.getBoolean("btaopt.disable.EntryMixin$Session")
                || Boolean.getBoolean("btaopt.disable.EntryMixin$Metadata"))) return false;
        if (name.equals("LocalLightMixin") && (Boolean.getBoolean("btaopt.lightBounds")
                || Boolean.getBoolean("btaopt.disable.ProviderMixin")
                || FabricLoader.getInstance().isModLoaded("halplibe"))) return false;
        if (name.equals("ProviderMixin") && (Boolean.getBoolean("btaopt.disable.ResidencyMixin")
                || Boolean.getBoolean("btaopt.disable.GeneratorMixin")
                || FabricLoader.getInstance().isModLoaded("halplibe"))) return false;
        if (name.equals("DecorationMixin") && FabricLoader.getInstance().isModLoaded("halplibe")) return false;
        if ((name.equals("SessionMixin") || name.equals("ViewerMixin") || name.equals("WorldKeysMixin") || name.equals("WorldAccessMixin")
                || name.equals("BackgroundMixin") || name.equals("MenuBgMixin")
                || name.equals("StartupMixin") || name.equals("CustomAnimMixin") || name.equals("TextureFileMixin")
                || name.equals("PreloadMixin") || name.equals("PackDefaultMixin") || name.equals("MipmapMixin")
                || name.equals("PerlinMixin")
                || name.startsWith("ColorizerMixin$") || name.startsWith("ChunkSectionIndexMixin$"))
                && FabricLoader.getInstance().isModLoaded("halplibe")) return false;
        if ((name.equals("VisibilityMixin") || name.equals("ParticleClipMixin") || name.equals("ParticleProgramMixin"))
                && (!Boolean.getBoolean("btaopt.visibility") || FabricLoader.getInstance().isModLoaded("halplibe"))) return false;
        if (name.startsWith("ProbeMixin$") && (!Boolean.getBoolean("btaopt.probes")
                || FabricLoader.getInstance().isModLoaded("halplibe"))) return false;
        if (name.equals("ItemMoveMixin") || name.equals("ItemCellMixin") || name.equals("ItemGridMixin")) {
            if (FabricLoader.getInstance().isModLoaded("halplibe")
                    || !Boolean.parseBoolean(System.getProperty("btaopt.items","true"))) return false;
            for (String dependency : List.of("ItemMoveMixin","ItemCellMixin","ItemGridMixin"))
                if (Boolean.getBoolean("btaopt.disable."+dependency)) return false;
        }
        if ((name.equals("TextWidthsMixin") || name.equals("FontInitMixin"))
                && (FabricLoader.getInstance().isModLoaded("halplibe") || Boolean.getBoolean("btaopt.disable.FontInitMixin")
                || Boolean.getBoolean("btaopt.disable.TextWidthsMixin"))) return false;
        if ((name.equals("CacheKeysMixin") || name.equals("EmptyTilesMixin"))
                && (!Boolean.getBoolean("btaopt.cursor") || FabricLoader.getInstance().isModLoaded("halplibe"))) return false;
        if ((name.equals("PathMixin") || name.equals("FrameMixin")) && FabricLoader.getInstance().isModLoaded("halplibe")) return false;
        if (name.equals("ScheduleMixin") && (FabricLoader.getInstance().isModLoaded("halplibe")
                || !Boolean.parseBoolean(System.getProperty("btaopt.schedule","true")))) return false;
        if (name.equals("SectionWireMixin") && FabricLoader.getInstance().isModLoaded("halplibe")) return false;
        if (name.startsWith("Fluid")) {
            if (FabricLoader.getInstance().isModLoaded("halplibe")
                    || !Boolean.parseBoolean(System.getProperty("btaopt.fluids","true"))) return false;
            for (String dependency : List.of("FluidModelMixin","FluidBoundsMixin","FluidCacheMixin"))
                if (Boolean.getBoolean("btaopt.disable."+dependency)) return false;
        }
        if (name.equals("ProgramMixin") || name.equals("UniformMixin")) {
            if (!Boolean.getBoolean("btaopt.uniforms") || FabricLoader.getInstance().isModLoaded("halplibe")
                    || Boolean.getBoolean("btaopt.disable.ProgramMixin") || Boolean.getBoolean("btaopt.disable.UniformMixin")) return false;
        }
        if (name.equals("BuriedMixin") || name.equals("ModelLightMixin") || name.equals("ModelDataMixin")) {
            if (FabricLoader.getInstance().isModLoaded("halplibe")
                    || !Boolean.parseBoolean(System.getProperty("btaopt.mixed","true"))) return false;
        }
        if (DIRECT && (name.equals("ResidentBatchMixin") || name.equals("ResidentChunksMixin")))
            return verified && !Boolean.getBoolean("btaopt.disable.AirMixin");
        if (name.equals("ResidentPassMixin") && !"interop".equals(System.getProperty("btaopt.renderer"))) return false;
        if (name.startsWith("Resident")) {
            if (!Set.of("gl","interop","zink").contains(System.getProperty("btaopt.renderer","stock"))
                    || FabricLoader.getInstance().isModLoaded("halplibe")
                    || Boolean.getBoolean("btaopt.indirect") || Boolean.getBoolean("btaopt.gpuUpload")) return false;
            for (String dependency : List.of("ResidentBatchMixin","ResidentChunksMixin","ResidentProgramMixin",
                    "ResidentListMixin","ResidentBufferMixin","ResidentWindowMixin","AirMixin","CompiledMixin","UvMixin"))
                if (Boolean.getBoolean("btaopt.disable."+dependency)) return false;
        }
        if (name.startsWith("Packed")) {
            if (!Boolean.getBoolean("btaopt.gpuUpload") || FabricLoader.getInstance().isModLoaded("halplibe")) return false;
            for (String dependency : List.of("PackedBufferMixin","PackedScopeMixin","PackedWindowMixin","AirMixin"))
                if (Boolean.getBoolean("btaopt.disable."+dependency)) return false;
        }
        if (name.startsWith("Indirect")) {
            if (!Boolean.getBoolean("btaopt.indirect") || FabricLoader.getInstance().isModLoaded("halplibe")) return false;
            for (String dependency : List.of("IndirectListMixin","IndirectWindowMixin","IndirectWorldMixin"))
                if (Boolean.getBoolean("btaopt.disable."+dependency)) return false;
        }
        if (name.startsWith("FinalSaveMixin$") || name.equals("CloseMixin") || name.equals("SaveWorkerMixin") || name.equals("SaveAdmissionMixin")) {
            if (Runtime.getRuntime().availableProcessors() < 4 || FabricLoader.getInstance().isModLoaded("halplibe")
                    || Boolean.getBoolean("btaopt.disable.finalWrites") && (name.startsWith("FinalSaveMixin$")
                    || !Boolean.getBoolean("btaopt.batch") && !Boolean.getBoolean("btaopt.audit"))) return false;
            for (String part : List.of("Pause","Frame","Receipt","Read","Lock","Delete","Flush","Client"))
                if (Boolean.getBoolean("btaopt.disable.FinalSaveMixin$"+part)) return false;
            for (String dependency : List.of("SaveMixin","SaveWorkerMixin","SaveAdmissionMixin","CloseMixin","RegionMixin","ChunkReadMixin"))
                if (Boolean.getBoolean("btaopt.disable."+dependency)) return false;
        }
        if (name.equals("TerrainWindowMixin") && (!Boolean.getBoolean("btaopt.gpuTerrain")
                || FabricLoader.getInstance().isModLoaded("halplibe") || Boolean.getBoolean("btaopt.lookahead")
                || !Boolean.parseBoolean(System.getProperty("btaopt.baseTerrain","true"))
                || Runtime.getRuntime().availableProcessors()<4)) return false;
        if (name.equals("TerrainPagesMixin") && (!Boolean.getBoolean("btaopt.terrainCache")
                || Boolean.getBoolean("btaopt.disable.BaseTerrainMixin"))) return false;
        if ((name.equals("BaseTerrainMixin") || name.equals("TerrainPagesMixin")) && (Runtime.getRuntime().availableProcessors() < 4
                || FabricLoader.getInstance().isModLoaded("halplibe") || Boolean.getBoolean("btaopt.lookahead")
                || Boolean.getBoolean("btaopt.disable.TerrainMixin") || Boolean.getBoolean("btaopt.disable.DensityMixin")
                || !Boolean.parseBoolean(System.getProperty("btaopt.baseTerrain","true")))) return false;
        if ((name.equals("AtlasBoxMixin") || name.equals("AtlasReloadMixin")) &&
                (FabricLoader.getInstance().isModLoaded("halplibe") || Boolean.getBoolean("btaopt.disable.AtlasMixin")
                        || !Boolean.parseBoolean(System.getProperty("btaopt.atlas", "true")))) return false;
        if (name.equals("Lights$Bounds") && (!Boolean.getBoolean("btaopt.lightBounds")
                || FabricLoader.getInstance().isModLoaded("halplibe"))) return false;
        if (name.equals("Lights$Neighbours") && (Boolean.getBoolean("btaopt.disable.Lights$Cursor")
                || !Boolean.parseBoolean(System.getProperty("btaopt.neighbours","true")))) return false;
        if ((name.equals("Lights$Cursor") || name.equals("Lights$Neighbours") || name.equals("ItemModelsMixin") || name.equals("CloneMixin")
                || name.equals("NbtArrayMixin") || name.equals("LightPagesMixin") || name.equals("SweepMixin"))
                && FabricLoader.getInstance().isModLoaded("halplibe")) return false;
        if (name.equals("FrustumMixin") && (Boolean.getBoolean("btaopt.disable.CameraMixin")
                || FabricLoader.getInstance().isModLoaded("halplibe"))) return false;
        if (name.equals("CompiledMixin") && Boolean.getBoolean("btaopt.disable.UvMixin")) return false;
        if (name.equals("BandsMixin") || name.equals("BandWritesMixin")) {
            if (!Boolean.getBoolean("btaopt.audit") && !Boolean.parseBoolean(System.getProperty("btaopt.bands", "true"))) return false;
            if (Boolean.getBoolean("btaopt.disable.BandsMixin")
                    || Boolean.getBoolean("btaopt.disable.BandWritesMixin")) return false;
            // External writers of raw section storage or live ticking flags require a full scan.
            if (FabricLoader.getInstance().isModLoaded("halplibe")) return false;
        }
        return verified && !Boolean.getBoolean("btaopt.disable." + name);
    }

    public String getRefMapperConfig() { return null; }
    private static final boolean DIRECT=Set.of("vulkan","direct").contains(System.getProperty("btaopt.renderer","stock"));

    public List<String> getMixins() {
        if (!DIRECT) return null;
        if (!knownStack || !verified || getClass().getResource("vk/Commands.class")==null
                || FabricLoader.getInstance().isModLoaded("halplibe"))
            throw new IllegalStateException("Vulkan client requires the pinned standalone build. Start stock separately.");
        var list=new ArrayList<String>();
        list.add("VulkanClient");
        if (FabricLoader.getInstance().isModLoaded("optfixture")) list.add("VulkanFixture");
        if (Boolean.parseBoolean(System.getProperty("btaopt.frameRenderer","true"))) {
            list.add("FrameScene");
            list.add("FrameComposite");
            list.add("FrameSky");
            list.add("FrameHud");
            if (!Boolean.getBoolean("btaopt.disable.hudText") && !Boolean.getBoolean("btaopt.disable.FontInitMixin"))
                list.add("FrameHud$Info");
            if (!Boolean.getBoolean("btaopt.uniforms") && !Boolean.getBoolean("btaopt.disable.frameMaterials"))
                list.add("FrameMaterials");
            if (Boolean.getBoolean("btaopt.vkProfile")) {
                list.add("FrameScene$Update");
                list.add("FrameScene$Input");
            }
            if (Boolean.getBoolean("btaopt.earlyPresent") || !Boolean.getBoolean("btaopt.disable.frameFlight"))
                list.add("FrameScene$Present");
            list.add("FrameScene$Actors");
            list.add("FrameScene$Particles");
            list.add("FrameTerrain");
            list.add("FrameTerrain$Entries");
        }
        return list;
    }
    public void acceptTargets(Set<String> own, Set<String> others) {}
    public void preApply(String name, ClassNode node, String mixin, IMixinInfo info) {
        // Mixin's NEW injector handles constructors, not primitive NEWARRAY.
        // Substitute only the private packet scratch allocation with the same
        // stack signature. An unexpected instruction layout keeps the allocator.
        if (!mixin.endsWith(".CodecMixin") || !name.equals("paulscode.sound.codecs.CodecJOrbis")) return;
        for (var method:node.methods) {
            if (!method.name.equals("decodeCurrentPacket") || !method.desc.equals("()[B")) continue;
            for (var op:method.instructions) {
                if (op instanceof IntInsnNode alloc && op.getOpcode()==Opcodes.NEWARRAY && alloc.operand==Opcodes.T_BYTE
                        && op.getPrevious() instanceof FieldInsnNode field && field.getOpcode()==Opcodes.GETFIELD
                        && field.owner.equals(node.name) && field.name.equals("convertedBufferSize") && field.desc.equals("I")
                        && op.getNext() instanceof VarInsnNode store && store.getOpcode()==Opcodes.ASTORE && store.var==1) {
                    method.instructions.set(op,new MethodInsnNode(Opcodes.INVOKESTATIC,
                            "dev/kxnar/bta/PcmPages","packet","(I)[B",false));
                    return;
                }
            }
        }
    }
    public void postApply(String name, ClassNode node, String mixin, IMixinInfo info) {
        if (DIRECT && mixin.endsWith(".FrameHud")) Inspector.attach(node);
        if (DIRECT && (mixin.endsWith(".VulkanClient") || mixin.endsWith(".VulkanFixture")))
            VulkanCalls.lower(node);
    }
}
