package btaoptimisations.vulkan;

import static btaoptimisations.vulkan.OpenGlState.*;

/**
 * Finds the images that draws go to. When one of BTA's passes over the whole picture is left out, draws to the
 * framebuffer that this pass would have read go straight to where it would have put the result.
 */
public final class RenderTargets {
    private RenderTargets() {}

    private static final int NONE = -1;

    /** BTA's framebuffer for the game, while its last pass is left out, and the one whose depth goes with it. */
    private static int gameFramebuffer = NONE, gameDepth = NONE;
    /** BTA's framebuffer for the world, while the pass over it is left out, and where that would have drawn to. */
    private static int worldFramebuffer = NONE, worldDestination;

    private static final RenderTarget redirectedGame = new RenderTarget(), redirectedWorld = new RenderTarget();

    /** Draws to this framebuffer go to the window's image, but keep using the framebuffer's own depth. */
    public static void redirectGame(int framebuffer) {
        gameFramebuffer = framebuffer;
        gameDepth = framebuffer;
    }

    /** Lets the game go on with another framebuffer's depth, so that the GPU does not have to change targets. */
    public static void useDepthForGame(int framebuffer) {
        gameDepth = framebuffer;
    }

    public static void endGame() {
        gameFramebuffer = gameDepth = NONE;
    }

    /** Draws to this framebuffer go to the image of the other one, which can itself be redirected. */
    public static void redirectWorld(int framebuffer, int destination) {
        worldFramebuffer = framebuffer;
        worldDestination = destination;
    }

    public static void endWorld() {
        worldFramebuffer = NONE;
    }

    /** Whether the correction in {@link ColourGrade} applies to draws to this target. */
    static boolean isGraded(RenderTarget target) {
        return ColourGrade.active && target == redirectedWorld;
    }

    /** What the next draw goes to. */
    static RenderTarget current() {
        return of(drawFramebuffer);
    }

    static RenderTarget of(int framebuffer) {
        if (framebuffer == worldFramebuffer) {
            redirectedWorld.color = of(worldDestination).color;
            redirectedWorld.depth = framebuffers.get(framebuffer).depth;
            return redirectedWorld;
        }
        if (framebuffer == gameFramebuffer) {
            redirectedGame.color = VulkanWindow.target().color;
            redirectedGame.depth = framebuffers.get(gameDepth).depth;
            return redirectedGame;
        }
        return framebuffer == 0 ? VulkanWindow.target() : framebuffers.get(framebuffer);
    }
}
