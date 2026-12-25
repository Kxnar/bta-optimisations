package dev.kxnar.bta.startup;

import dev.kxnar.bta.audio.PacketBufferRewriter;
import dev.kxnar.bta.vulkan.VulkanSupport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Decides at startup which of our patches apply. This is the first code of the mod that runs, and Mixin
 * calls it because {@code btaopt.mixins.json} names it as the plugin.
 *
 * <ol>
 *   <li>{@link ClientCheck}: with any other version of BTA, nothing is patched at all.
 *   <li>{@link ModCompatibility}: what the other mods change. A patch that needs the same code is left out.
 *   <li>The settings, and {@code btaopt.disable.NAME} for a single patch.
 * </ol>
 *
 * Patches are known by the name of their class without its package, as in {@code TickMixin} or
 * {@code PausesMixin$Worlds}. {@link PatchGroups} says which of them only work together.
 */
public final class PatchSelector implements IMixinConfigPlugin {
    private static final String MIXIN_FOLDER = "dev/kxnar/bta/mixin/";
    /** An entry of btaopt.mixins.json, such as "world.TickMixin" or "pacing.PausesMixin$Worlds". */
    private static final Pattern MIXIN_ENTRY = Pattern.compile("\"(\\w+\\.\\w+Mixin(?:\\$\\w+)?)\"");

    /** Whether this is the BTA we know. If not, no patch applies. */
    private boolean verified;

    private boolean useVulkan;
    /** Names of the patches that do not apply. */
    private final Set<String> off = new HashSet<>();

    static void log(String line) {
        System.out.println("[BTA Optimisations] " + line);
    }

    // ---- What Mixin calls.

    @Override
    public void onLoad(String mixinPackage) {
        Settings.load();
        String renderer = Settings.get("renderer");
        boolean wantsVulkan = !Set.of("opengl", "gl").contains(renderer);
        try {
            // The first runs in the background while the other two look at the driver and the mods.
            var client = new ClientCheck();
            String noVulkan = wantsVulkan ? VulkanSupport.problem(renderer.equals("auto")) : "renderer=" + renderer;
            var mods = ModCompatibility.scan();
            String different = client.differentClass();
            if (different == null) {
                log("Verified " + client.classCount + " client classes");
                decide(mods, noVulkan);
                verified = true;
            } else
                log("This is not Better than Adventure! 8.0.1 (" + different + " is different), so nothing is patched");
        } catch (Exception e) {
            log("Startup check failed, so nothing is patched: " + e);
        } finally {
            System.setProperty("btaopt.renderer", verified && useVulkan ? "vulkan" : "opengl");
        }
    }

    @Override
    public boolean shouldApplyMixin(String target, String mixin) {
        return verified && !off.contains(simpleName(mixin));
    }

    /** The patches for Vulkan, which are not in btaopt.mixins.json. */
    @Override
    public List<String> getMixins() {
        if (!verified || !useVulkan) return null;
        var names = new ArrayList<>(PatchGroups.VULKAN);
        if (Boolean.getBoolean("btaopt.vkProfile")) names.addAll(PatchGroups.VULKAN_PROFILE);
        if (FabricLoader.getInstance().isModLoaded("optfixture")) names.add("VulkanFixture");
        names.removeAll(off);
        names.replaceAll(name -> PatchGroups.VULKAN_PACKAGE + name);
        return names;
    }

    /** Changes that Mixin has no annotation for. */
    @Override
    public void preApply(String target, ClassNode node, String mixin, IMixinInfo info) {
        if (mixin.contains(".StaticsMixin$")) {
            if (StaticFieldRewriter.rewrite(node) == 0) throw new IllegalStateException("No static state in " + target);
        } else if (mixin.endsWith(".CodecMixin")) PacketBufferRewriter.rewrite(node);
    }

    @Override
    public void postApply(String target, ClassNode node, String mixin, IMixinInfo info) {
        if (mixin.endsWith(".VulkanClient") || mixin.endsWith(".VulkanFixture")) OpenGlCallRewriter.lower(node);
        else if (mixin.endsWith(".GlBridge")) OpenGlCallRewriter.bridge(node);
    }

    @Override
    public void acceptTargets(Set<String> own, Set<String> others) {}

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    // ---- The decision.

    private void decide(ModCompatibility mods, String noVulkan) throws IOException {
        var patches = readPatches();
        for (var patch : patches.entrySet()) {
            String name = patch.getKey(), mod = mods.clash(patch.getValue());
            if (mod != null) disable(name, "the mod " + mod + " changes the same code");
            if (Boolean.getBoolean("btaopt.disable." + name)) disable(name, "it is disabled");
        }
        disableIncompleteGroups();

        boolean ourWorld = isAllowed("world", worldConflict(mods)) && Collections.disjoint(off, PatchGroups.WORLD);
        boolean ourMeshes = isAllowed("meshes", meshConflict(mods)) && Collections.disjoint(off, PatchGroups.MESHES);
        for (var patch : patches.entrySet()) {
            String name = patch.getKey();
            for (String target : ModCompatibility.targets(patch.getValue())) {
                if (!ourWorld && (PatchGroups.WORLD.contains(name) || PatchGroups.isWorldCode(target))) off.add(name);
                if (!ourMeshes && (PatchGroups.MESHES.contains(name) || PatchGroups.isMeshCode(target))) off.add(name);
            }
        }
        disableIncompleteGroups();

        String sceneMod = sceneConflict(mods);
        if (sceneMod != null) disable("FrameScene", "the mod " + sceneMod + " adds to the scene");
        if (noVulkan == null) noVulkan = vulkanConflict(mods, ourMeshes);
        useVulkan = noVulkan == null;

        if (Boolean.getBoolean("btaopt.trace")) log("Not applied: " + new TreeSet<>(off));
        log("Renderer: " + (useVulkan ? "Vulkan" : "OpenGL, because " + noVulkan) + ". Chunks on all cores: "
                + (ourWorld ? "on" : "off") + ". Meshes on all cores: " + (ourMeshes ? "on" : "off") + ". Examined "
                + mods.examined + " other mods");
    }

    private void disable(String name, String reason) {
        if (off.add(name)) log("Without " + name + ", because " + reason);
    }

    private void disableIncompleteGroups() {
        for (var group : PatchGroups.TOGETHER) if (!Collections.disjoint(group, off)) off.addAll(group);
    }

    /** Whether a part of the mod may be used, given its setting and a mod that it could clash with, or null. */
    private boolean isAllowed(String setting, String mod) {
        String value = Settings.get(setting);
        if (value.equals("off") || value.equals("false")) return false;
        if (mod == null || value.equals("on") || value.equals("true")) return true;
        log("The mod " + mod + " changes code that the setting " + setting + " replaces, so that is off. Set " + setting
                + "=on in config/btaoptimisations.properties to use it anyway");
        return false;
    }

    // ---- Which mod, if any, is in the way.

    private static String worldConflict(ModCompatibility mods) {
        String mod = null;
        for (var change : mods.changes)
            if (change.owner().equals("*") || PatchGroups.isWorldCode(change.owner())) mod = change.mod();
        if (mod == null && !mods.storage.isEmpty())
            mod = mods.storage.iterator().next();
        return mod;
    }

    private static String meshConflict(ModCompatibility mods) {
        String mod = null;
        for (var change : mods.changes) {
            if (change.owner().equals("*")) mod = change.mod();
            // Reloading is where mods add models of their own, which is fine.
            if (PatchGroups.isMeshCode(change.owner()) && !change.method().equals("reload")) mod = change.mod();
        }
        if (mod != null) return mod;
        return mods.touches(
                "net/minecraft/client/render/RenderGlobal",
                "<init>",
                "allChanged",
                "resortChunks",
                "render",
                "setDirty",
                "updateDirtyChunks",
                "cull");
    }

    /** With a mod that draws something extra, BTA's own code goes through the scene, also with Vulkan. */
    private static String sceneConflict(ModCompatibility mods) {
        String mod = mods.touches(
                "net/minecraft/client/render/WorldRenderer",
                "renderWorld",
                "setupCamera",
                "renderHand",
                "renderPrecipitation");
        if (mod != null) return mod;
        for (String owner :
                List.of("net/minecraft/client/render/RenderGlobal", "net/minecraft/client/render/ParticleEngine"))
            for (var change : mods.changes)
                if (change.owner().equals(owner) && change.method().matches("\\*|render.*")) return change.mod();
        return null;
    }

    /** Why Vulkan cannot be used although the driver could, or null. */
    private String vulkanConflict(ModCompatibility mods, boolean ourMeshes) {
        if (!ourMeshes) return "it needs our terrain meshes";
        if (!Settings.get("renderer").equals("vulkan") && !mods.missing.isEmpty()) {
            var first = mods.missing.entrySet().iterator().next();
            return "the mod " + first.getValue() + " uses " + first.getKey();
        }
        for (String name : PatchGroups.VULKAN_ESSENTIAL) if (off.contains(name)) return name + " is off";
        return null;
    }

    // ---- Our own patches.

    /** All of our mixin classes by name, read from this jar. */
    private Map<String, ClassNode> readPatches() throws IOException {
        String config;
        try (var in = getClass().getResourceAsStream("/btaopt.mixins.json")) {
            config = new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8);
        }
        var paths = new ArrayList<String>();
        for (var entries = MIXIN_ENTRY.matcher(config); entries.find(); ) paths.add(entries.group(1));
        for (String name : PatchGroups.VULKAN) paths.add(PatchGroups.VULKAN_PACKAGE + name);
        var patches = new TreeMap<String, ClassNode>();
        for (String path : paths)
            try (var in = getClass().getResourceAsStream("/" + MIXIN_FOLDER + path.replace('.', '/') + ".class")) {
                if (in != null) patches.put(simpleName(path), ModCompatibility.read(in.readAllBytes()));
            }
        return patches;
    }

    /** The name without its package, so that patches can move between packages. */
    private static String simpleName(String mixin) {
        return mixin.substring(mixin.lastIndexOf('.') + 1);
    }
}
