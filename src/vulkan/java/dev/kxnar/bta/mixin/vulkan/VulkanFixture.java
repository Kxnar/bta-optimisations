package dev.kxnar.bta.mixin.vulkan;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/** Lower the final pinned call sites after the ordinary gameplay and fixture hooks. */
@Pseudo
@Mixin(
        priority = 50,
        remap = false,
        targets = {
            "fixture.AngleCheck",
            "fixture.Checks",
            "fixture.ContainerCheck",
            "fixture.FluidTrial",
            "fixture.LegacyClock",
            "fixture.Lifecycle",
            "fixture.LightTrace",
            "fixture.MeshTrial",
            "fixture.MixedTrial",
            "fixture.PackCheck",
            "fixture.ParticleFrames",
            "fixture.QuitTrial",
            "fixture.Scenario",
            "fixture.SectionTrial",
            "fixture.TerrainTimers",
            "fixture.TerrainViews",
            "fixture.UploadTrial",
            "fixture.ViewTrial"
        })
abstract class VulkanFixture {}
