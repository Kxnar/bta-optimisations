package dev.kxnar.bta.startup;

import java.util.List;
import java.util.Set;

/** Which patches belong together, and which of BTA's code the larger parts of the mod depend on. */
final class PatchGroups {
    private PatchGroups() {}

    /**
     * The chunk pipeline (setting "world"). It is all or nothing, and without it none of our patches for
     * {@link #isWorldCode} apply either.
     */
    static final Set<String> WORLD = Set.of(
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

    /** The mesh builder (setting "meshes"), in the same way. */
    static final Set<String> MESHES = Set.of("GridMixin", "CullMixin", "StaticsMixin$Meshes");

    /** Smaller groups. If one of these cannot apply, the others in its group are left out as well. */
    static final List<Set<String>> TOGETHER = List.of(
            Set.of("EntryMixin$Session", "EntryMixin$Metadata"),
            Set.of("ItemMoveMixin", "ItemCellMixin", "ItemGridMixin"),
            Set.of("TextWidthsMixin", "FontInitMixin"),
            Set.of("FluidModelMixin", "FluidBoundsMixin", "FluidCacheMixin"),
            Set.of("CompiledMixin", "UvMixin"),
            Set.of("BandsMixin", "BandWritesMixin"),
            Set.of("AtlasMixin", "AtlasBoxMixin", "AtlasReloadMixin"),
            Set.of("CollisionMixin", "SweepMixin"),
            Set.of(
                    "SlicesMixin",
                    "PaceMixin",
                    "PausesMixin$Ticks",
                    "PausesMixin$LastTick",
                    "PausesMixin$Spawning",
                    "PausesMixin$Particles",
                    "LateTickMixin$Sky",
                    "LateTickMixin$Entities",
                    "LateTickMixin$Camera",
                    "LateTickMixin$ViewBobbing",
                    "LateTickMixin$BlockEntities",
                    "LateTickMixin$Particles",
                    "LateTickMixin$Pickups"));

    /** Where the patches for Vulkan are, below the mixin package. */
    static final String VULKAN_PACKAGE = "vulkan.";

    static final List<String> VULKAN = List.of(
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
    /** Without one of these there can be no picture. */
    static final List<String> VULKAN_ESSENTIAL = List.of("VulkanClient", "GlBridge", "FrameComposite", "FrameTerrain");
    /** Measures parts of a frame, for btaopt.vkProfile. */
    static final List<String> VULKAN_PROFILE = List.of("FrameScene$Update", "FrameScene$Input", "FrameScene$Marks");

    /** Looks like part of a world, but belongs to building meshes. */
    private static final String CHUNK_CACHE = "net/minecraft/core/world/chunk/ChunkCache";

    /** BTA's classes that our chunk pipeline replaces, calls from several threads, or reads directly. */
    static boolean isWorldCode(String className) {
        return !className.startsWith(CHUNK_CACHE)
                && (className.startsWith("net/minecraft/core/world/generate/")
                        || className.startsWith("net/minecraft/core/world/chunk/")
                        || className.startsWith("net/minecraft/core/world/lighting/")
                        || className.startsWith("net/minecraft/core/world/save/")
                        || className.startsWith("net/minecraft/client/world/chunk/"));
    }

    /** The same for our mesh builder. */
    static boolean isMeshCode(String className) {
        return className.startsWith(CHUNK_CACHE)
                || className.startsWith("net/minecraft/client/render/terrain/")
                || className.startsWith("net/minecraft/client/render/LightingCache")
                || className.startsWith("net/minecraft/client/render/block/model/")
                || className.startsWith("org/useless/dragonfly/models/block/");
    }
}
