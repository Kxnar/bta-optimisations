package btaoptimisations.mixin.vulkan;

import btaoptimisations.mesh.VisibleSections;
import btaoptimisations.vulkan.TerrainRenderer;
import net.minecraft.client.gui.hud.HudIngame;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Slice;

/**
 * Corrects the debug screen. It names OpenGL as what draws the game, and counts the chunks that BTA's own renderer
 * has, which are none. A client without these texts simply shows them as they are.
 */
@Mixin(value = HudIngame.class, remap = false)
abstract class DebugHudMixin {
    @ModifyConstant(method = "renderGameOverlay", constant = @Constant(stringValue = "OpenGL "), require = 0)
    private String opt$api(String name) {
        return "Vulkan 1.3 as OpenGL ";
    }

    /** The first number after " T: " is that of the visible sections. */
    @ModifyArg(
            method = "renderGameOverlay",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Ljava/lang/StringBuilder;append(I)Ljava/lang/StringBuilder;",
                            ordinal = 0),
            slice = @Slice(from = @At(value = "CONSTANT", args = "stringValue= T: ")),
            require = 0)
    private int opt$visible(int none) {
        return TerrainRenderer.visibleSections();
    }

    /** The second is that of all sections. */
    @ModifyArg(
            method = "renderGameOverlay",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Ljava/lang/StringBuilder;append(I)Ljava/lang/StringBuilder;",
                            ordinal = 1),
            slice = @Slice(from = @At(value = "CONSTANT", args = "stringValue= T: ")),
            require = 0)
    private int opt$total(int none) {
        return VisibleSections.MAIN.packets();
    }

    /** The third is that of the sections that are ready to be drawn. */
    @ModifyArg(
            method = "renderGameOverlay",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Ljava/lang/StringBuilder;append(I)Ljava/lang/StringBuilder;",
                            ordinal = 2),
            slice = @Slice(from = @At(value = "CONSTANT", args = "stringValue= T: ")),
            require = 0)
    private int opt$ready(int none) {
        return VisibleSections.MAIN.packets();
    }
}
