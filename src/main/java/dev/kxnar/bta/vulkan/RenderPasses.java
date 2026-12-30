package dev.kxnar.bta.vulkan;

import static dev.kxnar.bta.vulkan.OpenGlState.*;
import static dev.kxnar.bta.vulkan.VulkanDevice.*;
import static dev.kxnar.bta.vulkan.VulkanRenderer.draws;
import static dev.kxnar.bta.vulkan.VulkanRenderer.recorder;
import static dev.kxnar.bta.vulkan.VulkanRenderer.submissions;
import static org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.vulkan.VK13.*;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;

/**
 * Between {@link #begin} and {@link #end} the GPU draws to one target. It cannot do much else in that time, such as
 * copying.
 */
final class RenderPasses {
    private RenderPasses() {}

    /** Used like the bits of glClear, none of which is 1. No pixel keeps its colour, but the new one is still to come. */
    static final int DISCARD_COLOR = 1;
    /** Do not attach the target's depth buffer to this pass (e.g. a fullscreen post pass with no depth test). */
    static final int NO_DEPTH = 2;

    private static final boolean SECOND_BUFFER = !Boolean.getBoolean("btaopt.disable.parts");
    private static boolean isOpen;
    /** What the GPU draws to, or did last. */
    private static VulkanTexture color, depth;

    static boolean isOpen() {
        return isOpen;
    }

    static boolean drawsTo(VulkanTexture texture) {
        return isOpen && texture == color;
    }

    /** Ends the current pass, if there is one, with all draws in it. */
    static void end() {
        recorder.finish();
        if (isOpen) vkCmdEndRendering(submissions.commands());
        isOpen = false;
    }

    /**
     * Ends the current pass unless it draws to this target. If the {@link SceneRecorder} is still busy with it, nobody waits
     * for that, and what follows goes into the second command buffer of the submission. Nothing is bound there, so this has
     * to come before anything is bound for the next draw.
     */
    static void leaveFor(RenderTarget next) {
        if (isOpen && !isActive(next)) leave();
    }

    private static void leave() {
        var submission = submissions.current();
        if (SECOND_BUFFER && isOpen && !submission.hasSecondPart() && recorder.endPassLater()) {
            isOpen = false;
            submission.beginSecondPart();
            draws.bound.forget();
        } else end();
    }

    private static boolean isActive(RenderTarget target) {
        return isOpen && target.color == color && target.depth == depth;
    }

    /** Draws go to this target from now on, on top of what it has. */
    static void begin(MemoryStack stack, RenderTarget target) {
        if (!isActive(target)) begin(stack, target, 0);
    }

    /** @param clear bits of glClear, {@link #DISCARD_COLOR} and {@link #NO_DEPTH} */
    static void begin(MemoryStack stack, RenderTarget target, int clear) {
        leave();
        TextureCopies.finishAll();
        color = target.color;
        depth = (clear & NO_DEPTH) != 0 ? null : target.depth;
        var main = target.main();
        var info = VkRenderingInfo.calloc(stack).sType$Default().layerCount(1);
        info.renderArea().extent().set(main.width, main.height);

        int colorLayout = 0;
        boolean discardColor = false;
        if (color != null) {
            color.opacity = null;
            colorLayout = GammaCurve.appliesTo(target) ? GammaCurve.LAYOUT : VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
            discardColor =
                    color.layout == VK_IMAGE_LAYOUT_UNDEFINED || (clear & (DISCARD_COLOR | GL_COLOR_BUFFER_BIT)) != 0;
        }
        int depthLayout = VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
        boolean discardDepth =
                depth != null && (depth.layout == VK_IMAGE_LAYOUT_UNDEFINED || (clear & GL_DEPTH_BUFFER_BIT) != 0);

        Barriers.attachments(stack, color, colorLayout, discardColor, depth, depthLayout, discardDepth);

        if (color != null) {
            var colors = VkRenderingAttachmentInfo.calloc(1, stack);
            int loadOp = (clear & GL_COLOR_BUFFER_BIT) != 0
                    ? VK_ATTACHMENT_LOAD_OP_CLEAR
                    : discardColor ? VK_ATTACHMENT_LOAD_OP_DONT_CARE : VK_ATTACHMENT_LOAD_OP_LOAD;
            colors.get(0)
                    .sType$Default()
                    .imageView(color.target)
                    .imageLayout(colorLayout)
                    .loadOp(loadOp)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            if ((clear & GL_COLOR_BUFFER_BIT) != 0) {
                colors.get(0).clearValue().color().float32(stack.floats(clearColor(target)));
            }
            info.pColorAttachments(colors);
        }
        if (depth != null) {
            var attachment = VkRenderingAttachmentInfo.calloc(stack);
            int loadOp = (clear & GL_DEPTH_BUFFER_BIT) != 0
                    ? VK_ATTACHMENT_LOAD_OP_CLEAR
                    : discardDepth ? VK_ATTACHMENT_LOAD_OP_DONT_CARE : VK_ATTACHMENT_LOAD_OP_LOAD;
            attachment
                    .sType$Default()
                    .imageView(depth.target)
                    .imageLayout(depthLayout)
                    .loadOp(loadOp)
                    .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
            if ((clear & GL_DEPTH_BUFFER_BIT) != 0) {
                attachment.clearValue().depthStencil().depth(clearDepth);
            }
            info.pDepthAttachment(attachment);
        }
        BufferCopies.finish();
        vkCmdBeginRendering(submissions.commands(), info);
        isOpen = true;
    }

    /** The colour of glClearColor, after the passes that this target does without. */
    static float[] clearColor(RenderTarget target) {
        float[] rgba = {clearRed, clearGreen, clearBlue, clearAlpha};
        if (RenderTargets.isGraded(target)) {
            for (int i = 0; i < 3; i++) rgba[i] = ColourGrade.apply(i, clearRed, clearGreen, clearBlue);
        }
        if (GammaCurve.appliesTo(target)) {
            for (int i = 0; i < 3; i++) rgba[i] = GammaCurve.apply(rgba[i]);
        }
        return rgba;
    }

    /** glClear */
    static void clear(int bits) {
        var target = RenderTargets.current();
        if (!depthWrite || target.depth == null) bits &= ~GL_DEPTH_BUFFER_BIT;
        if (colorMask == 0 || target.color == null) bits &= ~GL_COLOR_BUFFER_BIT;
        bits &= GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT;
        if (bits == 0) return;
        try (var stack = MemoryStack.stackPush()) {
            if (!scissorTest && !isActive(target)) {
                begin(stack, target, bits);
                return;
            }
            var area = VkRect2D.calloc(stack);
            if (!findArea(target, area)) return;
            begin(stack, target);
            int aspects = 0;
            if ((bits & GL_COLOR_BUFFER_BIT) != 0) aspects |= VK_IMAGE_ASPECT_COLOR_BIT;
            if ((bits & GL_DEPTH_BUFFER_BIT) != 0) aspects |= VK_IMAGE_ASPECT_DEPTH_BIT;
            recorder.clear(
                    aspects,
                    clearColor(target),
                    clearDepth,
                    area.offset().x(),
                    area.offset().y(),
                    area.extent().width(),
                    area.extent().height());
        }
    }

    /**
     * Finds the part of the target that draws can change.
     * @return false if there is none
     */
    static boolean findArea(RenderTarget target, VkRect2D area) {
        var image = target.main();
        int left = 0, bottom = 0, right = image.width, top = image.height;
        if (scissorTest) {
            left = Math.max(left, scissor[0]);
            bottom = Math.max(bottom, scissor[1]);
            right = Math.min(right, scissor[0] + scissor[2]);
            top = Math.min(top, scissor[1] + scissor[3]);
        }
        if (left >= right || bottom >= top) return false;
        area.offset().set(left, target.isWindow() ? image.height - top : bottom);
        area.extent().set(right - left, top - bottom);
        return true;
    }
}
