package bench;

/** What tools/bench.py asked for. Its --help says more about each. */
final class Options {
    private Options() {}

    // ---- What to do, and for how many nanoseconds.

    static final long TITLE = seconds("title", 3);
    static final long LOADING = seconds("warm", 0);
    static final long STANDING = seconds("still", 10);
    static final long FLYING = seconds("fly", 20);
    static final long GLIDING = seconds("glide", 0);
    static final int JUMPS = number("jumps", 2);
    static final int REOPEN = number("reopen", 0);
    static final int PICTURE_PAIRS = number("pairs", 0);
    static final boolean TOUR = isOn("tour");
    static final int FURNACES = number("furnaces", 0);

    /** Play this script instead of all of the above, see {@link Play}. */
    static final String SCRIPT = text("play");

    // ---- The world.

    static final int RENDER_DISTANCE = number("rd", 12);
    static final long SEED = Long.getLong("bench.seed", 12345);
    /** Open this save instead of a new world. */
    static final String SAVE = text("open");
    /** Name of a constant in WorldTypes. */
    static final String WORLD_TYPE = text("world");

    static final int DIMENSION = number("dim", 0);
    static final boolean PORTAL_RETURN = isOn("portalReturn");
    static final int TIME_OF_DAY = number("time", 6000);

    // ---- How to do it.

    /** Of the flight, in blocks per second. */
    static final double SPEED = Double.parseDouble(System.getProperty("bench.speed", "40"));
    /** Of the screen that {@link Gliding} imagines. */
    static final double REFRESH_RATE = Double.parseDouble(System.getProperty("bench.hz", "120"));

    static final boolean VSYNC = isOn("vsync");
    static final boolean TURN_HEAD = isOn("look");
    static final boolean SWING = isOn("swing");
    static final boolean HURRY = isOn("hurry");
    static final boolean SURVIVAL_KIT = isOn("kit");
    static final boolean RESIZE = isOn("resize");
    static final boolean RELOAD = isOn("reload");
    /** How long to wait for a full view before giving up. */
    static final long LIMIT = seconds("limit", 240);

    // ---- What to write down.

    static final boolean PICTURES = isOn("shots") || TOUR;
    static final boolean TEXTURES = isOn("textures");
    static final boolean HEAP = isOn("heap");
    static final String DUMP = text("dump");

    private static String text(String name) {
        return System.getProperty("bench." + name, "");
    }

    private static boolean isOn(String name) {
        return Boolean.getBoolean("bench." + name);
    }

    private static int number(String name, int otherwise) {
        return Integer.getInteger("bench." + name, otherwise);
    }

    private static long seconds(String name, int otherwise) {
        return number(name, otherwise) * 1_000_000_000L;
    }
}
