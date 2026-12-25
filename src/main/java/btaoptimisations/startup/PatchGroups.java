package btaoptimisations.startup;

import java.util.List;
import java.util.Set;

/** Which patches belong together, and which of BTA's code the larger parts of the mod depend on. */
final class PatchGroups {
    private PatchGroups() {}

    /**
     * The chunk pipeline (setting "world"). If one of these cannot apply, none of them do, and neither does any other patch
     * of {@link #isWorldCode}.
     */
    static final Set<String> WORLD = Set.of(
            "ChunkProviderMixin",
            "LightingEngineMixin",
            "WorldChangeMixin",
            "ChunkAccessMixin",
            "WorldHooksMixin",
            "NetherOceanMixin",
            "StaticFieldsMixin$World",
            "SaveChunksMixin",
            "WorldCloseMixin",
            "BackgroundSaveMixin$OpenWorld",
            "BackgroundSaveMixin$LeaveButton",
            "WorldOpenMixin$Session");

    /** The mesh builder (setting "meshes"). The same rule applies, with {@link #isMeshCode}. */
    static final Set<String> MESHES = Set.of("SectionGridMixin", "VisibleSectionsMixin", "StaticFieldsMixin$Meshes");

    /** Smaller groups. If one of these cannot apply, the others in its group are left out as well. */
    static final List<Set<String>> TOGETHER = List.of(
            Set.of("WorldOpenMixin$Session", "WorldOpenMixin$Metadata"),
            Set.of("EntityGridMoveMixin", "EntityGridMemberMixin", "EntityGridMixin"),
            Set.of("FluidModelMixin", "FluidBoundsMixin", "FluidSurfaceMixin"),
            Set.of("BoxModelMixin", "ModelReloadMixin", "AtlasCoordinatesMixin"),
            Set.of("ChunkHooksMixin$Section", "RandomTicksMixin"),
            Set.of("AtlasStitchMixin", "AtlasIconSizeMixin", "AtlasReloadMixin"),
            Set.of("PlainCollisionShapeMixin", "MovementSweepMixin"),
            Set.of("KeptRecipesMixin$Lists", "KeptRecipesMixin$Changes"),
            Set.of(
                    "SlicedTickMixin",
                    "FrameStartMixin",
                    "TickPausesMixin$Ticks",
                    "TickPausesMixin$LastTick",
                    "TickPausesMixin$Spawning",
                    "TickPausesMixin$Particles",
                    "LateTickViewMixin$Sky",
                    "LateTickViewMixin$Entities",
                    "LateTickViewMixin$Camera",
                    "LateTickViewMixin$ViewBobbing",
                    "LateTickViewMixin$BlockEntities",
                    "LateTickViewMixin$Particles",
                    "LateTickViewMixin$Pickups"));

    /** Where the patches for Vulkan are, below the mixin package. */
    static final String VULKAN_PACKAGE = "vulkan.";

    static final List<String> VULKAN = List.of(
            "VulkanWindowMixin",
            "OpenGlToVulkanMixin",
            "StandardUniformsMixin",
            "VideoMemoryMixin",
            "PostProcessingMixin",
            "DebugHudMixin",
            "VignetteMixin",
            "BackgroundLastMixin",
            "CloudsMixin",
            "SeparateFacesMixin$Scene",
            "SeparateFacesMixin$Particles",
            "FrameSubmitMixin",
            "TerrainMixin");
    /** Without one of these there can be no picture. */
    static final List<String> VULKAN_ESSENTIAL =
            List.of("VulkanWindowMixin", "OpenGlToVulkanMixin", "PostProcessingMixin", "TerrainMixin");
    /** Measures the parts of a frame, for the option vkProfile. */
    static final List<String> VULKAN_PROFILE = List.of("FrameTimesMixin", "FrameTimesMixin$Name");

    /** Is in a package of the world, but only used to build meshes. */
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

    /** BTA's classes that our mesh builder replaces, calls from several threads, or reads directly. */
    static boolean isMeshCode(String className) {
        return className.startsWith(CHUNK_CACHE)
                || className.startsWith("net/minecraft/client/render/terrain/")
                || className.startsWith("net/minecraft/client/render/LightingCache")
                || className.startsWith("net/minecraft/client/render/block/model/")
                || className.startsWith("org/useless/dragonfly/models/block/");
    }
}
