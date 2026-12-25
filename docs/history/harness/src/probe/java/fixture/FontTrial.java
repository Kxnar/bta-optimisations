package fixture;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.font.FontDefault;
import net.minecraft.client.render.font.FontFile;
import net.minecraft.client.render.font.Fonts;
import net.minecraft.core.util.helper.MathHelper;

final class FontTrial {
    private static final String LABEL = "AAAABBBB";

    static void glyphs(Minecraft minecraft, int expected) {
        int width = minecraft.font.stringWidth(Fonts.DEFAULT, LABEL);
        if (width != expected || minecraft.font.stringWidth(Fonts.DEFAULT, LABEL) != width)
            throw new AssertionError("pack glyph width " + width + " expected " + expected);
    }

    static int current(Minecraft minecraft) {
        return minecraft.font.stringWidth(Fonts.DEFAULT, LABEL);
    }

    static void verify(Minecraft minecraft) throws Exception {
        var test = new Checks();
        for (int n : FontFile.CHARACTER_INDICES) test.data.writeInt(n);
        var keys = List.of(
                "Hello!",
                "§aGreen §rplain",
                "§<ffcc00>Gold",
                "§kNoise",
                "§<broken",
                "§x§z§+§-",
                "漢字 and Кириллица",
                "Combining e\u0301 glyph",
                "AaAa",
                "BBBB",
                "a\nb\tcd",
                "🙂!?!",
                "§",
                "a".repeat(129));
        for (var font : List.of(Fonts.DEFAULT, Fonts.UNICODE, Fonts.MONOSPACE)) {
            for (int pass = 0; pass < 32; pass++)
                for (String s : keys) {
                    double raw = minecraft.font.stringWidthDouble(font, s);
                    int n = minecraft.font.stringWidth(font, s);
                    if (n != MathHelper.ceil(raw)) throw new AssertionError("wrong measured width");
                    test.data.writeDouble(raw);
                    test.data.writeInt(n);
                    test.data.writeDouble(minecraft.font.stringWidthDouble(s));
                }
            var label = new StringBuilder("Status");
            for (int k = 0; k < 8; k++) {
                label.append('X');
                test.data.writeInt(minecraft.font.stringWidth(font, label));
            }
        }
        var custom = new FontDefault("test") {
            int calls;

            @Override
            public boolean canRenderChar(char c) {
                ++calls;
                return false;
            }
        };
        for (int i = 0; i < 8; i++) minecraft.font.stringWidth(custom, LABEL);
        if (custom.calls != 8 * LABEL.length()) throw new AssertionError("custom font skipped");
        test.report("glyphs-" + FontFile.CHARACTER_INDICES.length);
    }

    static void trial(Minecraft minecraft) throws Exception {
        String[] labels = new String[256];
        for (int i = 0; i < labels.length; i++)
            labels[i] = switch (i % 4) {
                case 0 -> "§aInventory §7(" + i + ")";
                case 1 -> "Guidebook page " + i;
                case 2 -> "§<fdaa09>Counter §r" + i;
                default -> "Light " + i + " / 15";
            };
        var digest = MessageDigest.getInstance("SHA-256");
        for (int pass = 0; pass < 4; pass++) {
            long code = 0;
            long start = System.nanoTime();
            for (int i = 0; i < 1048576; i++) {
                String key = labels[(i & 31) == 31 ? (i >> 5) & 255 : i & 31];
                int n = minecraft.font.stringWidth(Fonts.DEFAULT, key);
                code = code * 31 + n;
            }
            long dt = System.nanoTime() - start;
            System.out.println("TEXT " + pass + " " + dt + " "
                    + HexFormat.of()
                            .formatHex(digest.digest(
                                    ByteBuffer.allocate(8).putLong(code).array())));
        }
    }
}
