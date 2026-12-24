package dev.kxnar.bta.startup;

import dev.kxnar.bta.vulkan.VulkanSupport;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.FutureTask;
import java.util.regex.Pattern;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Decides at startup which patches apply. All of them need the exact client that
 * they were written for. Prism merges that client with Beta, so this checks the
 * original class bytes and not the merged jar.
 */
public final class PatchSelector implements IMixinConfigPlugin {
    private static final String MIXINS = "dev/kxnar/bta/mixin/";
    /** Classes that our chunk pipeline replaces, calls from several threads, or reads directly. */
    private static final List<String> WORLD = List.of(
            "net/minecraft/core/world/generate/",
            "net/minecraft/core/world/chunk/",
            "net/minecraft/core/world/lighting/",
            "net/minecraft/core/world/save/",
            "net/minecraft/client/world/chunk/");
    /** The same for the mesh builder. A longer prefix wins. */
    private static final List<String> MESHES = List.of(
            "net/minecraft/client/render/terrain/",
            "net/minecraft/core/world/chunk/ChunkCache",
            "net/minecraft/client/render/LightingCache",
            "net/minecraft/client/render/block/model/",
            "org/useless/dragonfly/models/block/");

    private static final Set<String> PIPELINE = Set.of(
            "ProviderMixin",
            "LocalLightMixin",
            "SessionMixin",
            "WorldKeysMixin",
            "SiteWorldMixin",
            "NetherMixin",
            "StaticsMixin$World",
            "SaveAdmissionMixin",
            "CloseMixin",
            "FinalSaveMixin$Client",
            "FinalSaveMixin$Pause",
            "EntryMixin$Session");
    private static final Set<String> BUILDER = Set.of("GridMixin", "CullMixin", "StaticsMixin$Meshes");
    /** Patches that only work together. */
    private static final List<Set<String>> TOGETHER = List.of(
            Set.of("EntryMixin$Session", "EntryMixin$Metadata"),
            Set.of("ItemMoveMixin", "ItemCellMixin", "ItemGridMixin"),
            Set.of("TextWidthsMixin", "FontInitMixin"),
            Set.of("FluidModelMixin", "FluidBoundsMixin", "FluidCacheMixin"),
            Set.of("CompiledMixin", "UvMixin"),
            Set.of("BandsMixin", "BandWritesMixin"),
            Set.of("AtlasMixin", "AtlasBoxMixin", "AtlasReloadMixin"),
            Set.of("Lights$Cursor", "Lights$Neighbours"),
            Set.of("CollisionMixin", "SweepMixin"),
            Set.of(
                    "SlicesMixin",
                    "PaceMixin",
                    "PausesMixin$Worlds",
                    "PausesMixin$Entities",
                    "PausesMixin$Actors",
                    "PausesMixin$Eyes",
                    "PausesMixin$Steps",
                    "PausesMixin$Tiles",
                    "PausesMixin$Particles",
                    "PausesMixin$Spawns",
                    "PausesMixin$Pickups"));

    private static final List<String> VULKAN = List.of(
            "VulkanClient",
            "GlBridge",
            "FrameComposite",
            "FrameSky",
            "FrameHud",
            "FrameHud$Info",
            "FrameHud$Toasts",
            "FrameMaterials",
            "FrameScene",
            "FrameScene$Present",
            "FrameScene$Actors",
            "FrameScene$Particles",
            "FrameTerrain");
    private static final List<String> PROFILE = List.of("FrameScene$Update", "FrameScene$Input", "FrameScene$Marks");

    /** Where the Vulkan mixins are, below the mixin package. */
    private static final String VULKAN_PACKAGE = "vulkan.";
    /** An entry of btaopt.mixins.json, such as "world.TickMixin" or "lighting.Lights$Cursor". */
    private static final Pattern MIXIN_PATH = Pattern.compile("\"(\\w+\\.(?:\\w+Mixin(?:\\$\\w+)?|Lights\\$\\w+))\"");

    private boolean verified, vulkan;
    private final Set<String> off = new HashSet<>();

    static void log(String line) {
        System.out.println("[BTA Optimisations] " + line);
    }

    // ---- Startup.

    public void onLoad(String pkg) {
        Settings.load();
        String renderer = Settings.get("renderer");
        boolean wanted = !Set.of("opengl", "gl").contains(renderer);
        try {
            // Mixin holds its lock here, so only this thread can load our classes.
            var checks = digests();
            String driver = wanted ? VulkanSupport.problem(renderer.equals("auto")) : "renderer=" + renderer;
            var mods = ModCompatibility.scan();
            String different = null;
            int classes = 0;
            for (var check : checks)
                for (var entry : check.get().entrySet()) {
                    classes++;
                    if (!entry.getValue()) different = entry.getKey();
                }
            if (different == null) {
                log("Verified " + classes + " client classes");
                decide(mods, driver);
                verified = true;
            } else
                log("This is not Better than Adventure! 8.0.1 (" + different + " is different), so nothing is patched");
        } catch (Exception e) {
            log("Startup check failed, so nothing is patched: " + e);
        } finally {
            System.setProperty("btaopt.renderer", verified && vulkan ? "vulkan" : "opengl");
        }
    }

    /** Whether each class is the one we know, a few threads at a time. */
    private List<FutureTask<Map<String, Boolean>>> digests() throws IOException {
        var pins = new Properties();
        try (InputStream file = getClass().getResourceAsStream("targets.properties")) {
            pins.load(Objects.requireNonNull(file));
        }
        var paths = new ArrayList<>(pins.stringPropertyNames());
        var checks = new ArrayList<FutureTask<Map<String, Boolean>>>();
        int step = paths.size() / 4 + 1;
        for (int from = 0; from < paths.size(); from += step) {
            var part = paths.subList(from, Math.min(paths.size(), from + step));
            var check = new FutureTask<Map<String, Boolean>>(() -> {
                var digest = MessageDigest.getInstance("SHA-256");
                var result = new HashMap<String, Boolean>();
                for (String path : part)
                    try (InputStream in = PatchSelector.class.getResourceAsStream("/" + path)) {
                        result.put(
                                path,
                                in != null
                                        && pins.getProperty(path)
                                                .equals(HexFormat.of().formatHex(digest.digest(in.readAllBytes()))));
                    }
                return result;
            });
            checks.add(check);
            var thread = new Thread(null, check, "BTA startup check", 0L, false);
            thread.setDaemon(true);
            thread.start();
        }
        return checks;
    }

    // ---- Other mods.

    private static final String WORLD_ON = "net/minecraft/core/world/chunk/ChunkCache";

    private static boolean in(List<String> area, String owner) {
        for (String prefix : area) if (owner.startsWith(prefix)) return true;
        return false;
    }

    private static boolean world(String owner) {
        return in(WORLD, owner) && !owner.startsWith(WORLD_ON);
    }

    private void decide(ModCompatibility mods, String driver) throws IOException {
        String world = null, meshes = null;
        for (var change : mods.changes) {
            if (change.owner().equals("*")) world = meshes = change.mod();
            if (world(change.owner())) world = change.mod();
            // Adding models is what the dispatcher is for.
            if (in(MESHES, change.owner()) && !change.method().equals("reload")) meshes = change.mod();
        }
        if (world == null && !mods.storage.isEmpty())
            world = mods.storage.iterator().next();
        if (meshes == null)
            meshes = mods.touches(
                    "net/minecraft/client/render/RenderGlobal",
                    "<init>",
                    "allChanged",
                    "resortChunks",
                    "render",
                    "setDirty",
                    "updateDirtyChunks",
                    "cull");

        var ours = ours();
        for (var entry : ours.entrySet()) {
            String name = entry.getKey(), who = mods.clash(entry.getValue());
            if (who != null) disable(name, "the mod " + who + " changes the same code");
            if (Boolean.getBoolean("btaopt.disable." + name)) disable(name, "it is disabled");
        }
        for (var group : TOGETHER) if (!Collections.disjoint(group, off)) off.addAll(group);
        boolean pipeline = allowed("world", world) && Collections.disjoint(off, PIPELINE);
        boolean builder = allowed("meshes", meshes) && Collections.disjoint(off, BUILDER);
        for (var entry : ours.entrySet()) {
            String name = entry.getKey();
            for (String owner : ModCompatibility.targets(entry.getValue())) {
                if (!pipeline && (PIPELINE.contains(name) || world(owner))) off.add(name);
                if (!builder && (BUILDER.contains(name) || in(MESHES, owner))) off.add(name);
            }
        }
        for (var group : TOGETHER) if (!Collections.disjoint(group, off)) off.addAll(group);
        // BTA's own traversal of the scene also runs with the Vulkan renderer.
        String scene = mods.touches(
                "net/minecraft/client/render/WorldRenderer",
                "renderWorld",
                "setupCamera",
                "renderHand",
                "renderPrecipitation");
        for (String owner :
                List.of("net/minecraft/client/render/RenderGlobal", "net/minecraft/client/render/ParticleEngine"))
            for (var change : mods.changes)
                if (scene == null
                        && change.owner().equals(owner)
                        && change.method().matches("\\*|render.*")) scene = change.mod();
        if (scene != null) disable("FrameScene", "the mod " + scene + " adds to the scene");

        String reason = driver;
        boolean forced = Settings.get("renderer").equals("vulkan");
        if (reason == null && !builder) reason = "it needs our terrain meshes";
        if (reason == null && !forced && !mods.missing.isEmpty()) {
            var first = mods.missing.entrySet().iterator().next();
            reason = "the mod " + first.getValue() + " uses " + first.getKey();
        }
        for (String name : List.of("VulkanClient", "GlBridge", "FrameComposite", "FrameTerrain"))
            if (reason == null && off.contains(name)) reason = name + " is off";
        vulkan = reason == null;
        if (Boolean.getBoolean("btaopt.trace")) log("Not applied: " + new TreeSet<>(off));
        log("Renderer: " + (vulkan ? "Vulkan" : "OpenGL, because " + reason) + ". Chunks on all cores: "
                + (pipeline ? "on" : "off") + ". Meshes on all cores: " + (builder ? "on" : "off") + ". Examined "
                + mods.examined + " other mods");
    }

    private boolean allowed(String setting, String mod) {
        String value = Settings.get(setting);
        if (value.equals("off") || value.equals("false")) return false;
        if (mod == null || value.equals("on") || value.equals("true")) return true;
        log("The mod " + mod + " changes code that the setting " + setting + " replaces, so that is off. Set " + setting
                + "=on in " + "config/btaoptimisations.properties to use it anyway");
        return false;
    }

    private void disable(String name, String reason) {
        if (off.add(name)) log("Without " + name + ", because " + reason);
    }

    /** Our own mixins by name, read from this jar. */
    private Map<String, ClassNode> ours() throws IOException {
        var result = new TreeMap<String, ClassNode>();
        String config;
        try (var in = getClass().getResourceAsStream("/btaopt.mixins.json")) {
            config = new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8);
        }
        var paths = new ArrayList<String>();
        for (var m = MIXIN_PATH.matcher(config); m.find(); ) paths.add(m.group(1));
        for (String name : VULKAN) paths.add(VULKAN_PACKAGE + name);
        for (String path : paths) {
            try (var in = getClass().getResourceAsStream("/" + MIXINS + path.replace('.', '/') + ".class")) {
                if (in != null) result.put(simpleName(path), ModCompatibility.read(in.readAllBytes()));
            }
        }
        return result;
    }

    // ---- Mixin.

    public boolean shouldApplyMixin(String target, String mixin) {
        return verified && !off.contains(simpleName(mixin));
    }

    public String getRefMapperConfig() {
        return null;
    }

    public List<String> getMixins() {
        if (!verified || !vulkan) return null;
        var names = new ArrayList<>(VULKAN);
        if (Boolean.getBoolean("btaopt.vkProfile")) names.addAll(PROFILE);
        if (FabricLoader.getInstance().isModLoaded("optfixture")) names.add("VulkanFixture");
        names.removeAll(off);
        names.replaceAll(name -> VULKAN_PACKAGE + name);
        return names;
    }

    /** Patches are switched off by the name of their class alone, so that they can move between packages. */
    private static String simpleName(String mixin) {
        return mixin.substring(mixin.lastIndexOf('.') + 1);
    }

    public void acceptTargets(Set<String> own, Set<String> others) {}

    public void preApply(String name, ClassNode node, String mixin, IMixinInfo info) {
        if (mixin.contains(".StaticsMixin$")) {
            if (StaticFieldRewriter.rewrite(node) == 0) throw new IllegalStateException("No static state in " + name);
        } else if (mixin.endsWith(".CodecMixin")) packets(name, node);
    }

    // Mixin's NEW injector handles constructors, not primitive NEWARRAY.
    // Substitute only the private packet scratch allocation with the same
    // stack signature. An unexpected instruction layout keeps the allocator.
    private static void packets(String name, ClassNode node) {
        if (!name.equals("paulscode.sound.codecs.CodecJOrbis")) return;
        for (var method : node.methods) {
            if (!method.name.equals("decodeCurrentPacket") || !method.desc.equals("()[B")) continue;
            for (var instruction : method.instructions) {
                if (instruction instanceof IntInsnNode alloc
                        && instruction.getOpcode() == Opcodes.NEWARRAY
                        && alloc.operand == Opcodes.T_BYTE
                        && instruction.getPrevious() instanceof FieldInsnNode field
                        && field.getOpcode() == Opcodes.GETFIELD
                        && field.owner.equals(node.name)
                        && field.name.equals("convertedBufferSize")
                        && field.desc.equals("I")
                        && instruction.getNext() instanceof VarInsnNode store
                        && store.getOpcode() == Opcodes.ASTORE
                        && store.var == 1) {
                    method.instructions.set(
                            instruction,
                            new MethodInsnNode(
                                    Opcodes.INVOKESTATIC, "dev/kxnar/bta/audio/PcmPages", "packet", "(I)[B", false));
                    return;
                }
            }
        }
    }

    public void postApply(String name, ClassNode node, String mixin, IMixinInfo info) {
        if (mixin.endsWith(".VulkanClient") || mixin.endsWith(".VulkanFixture")) OpenGlCallRewriter.lower(node);
        else if (mixin.endsWith(".GlBridge")) OpenGlCallRewriter.bridge(node);
    }
}
