package fixture;

import java.util.ArrayList;
import java.util.Comparator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.dynamictexture.DynamicTextureCustom;

/** Exercise actual sheet frames, including fractional blends, without advancing random clocks. */
final class FrameTrial {
    private record Sheet(DynamicTextureCustom sprite, int count, byte[][] saved) {
        Sheet(DynamicTextureCustom sprite) throws Exception {
            this(
                    sprite,
                    (int) Scenario.field(sprite, "frameCount"),
                    new byte[sprite.targetTexture.parentAtlas.layerCount][]);
            for (int i = 0; i < saved.length; i++)
                saved[i] = sprite.getImageData(i).clone();
        }

        void restore() {
            for (int i = 0; i < saved.length; i++)
                System.arraycopy(saved[i], 0, sprite.getImageData(i), 0, saved[i].length);
        }
    }

    static void run(Minecraft minecraft, boolean timed) throws Exception {
        var copy = DynamicTextureCustom.class.getDeclaredMethod("transferFrame", int.class);
        var blend =
                DynamicTextureCustom.class.getDeclaredMethod("transferBlendedFrame", int.class, int.class, float.class);
        copy.setAccessible(true);
        blend.setAccessible(true);
        var sheets = new ArrayList<Sheet>();
        for (var live : minecraft.textureManager.dynamicTextures.values())
            if (live.getClass() == DynamicTextureCustom.class) sheets.add(new Sheet((DynamicTextureCustom) live));
        sheets.sort(Comparator.comparing(s -> s.sprite.targetTexture.namespaceId.toString()));
        if (sheets.size() < 8) throw new AssertionError("missing animated textures");
        try {
            for (int pass = 0; pass < (timed ? 4 : 1); pass++) {
                var trace = new Checks();
                long start = System.nanoTime();
                for (int step = 0; step < (timed ? 512 : 64); step++)
                    for (Sheet sheet : sheets) {
                        var target = sheet.sprite;
                        int frame = step % sheet.count;
                        if ((step & 1) == 0) copy.invoke(target, frame);
                        else {
                            float fraction = switch (step & 31) {
                                case 1 -> 0f;
                                case 3 -> 1f;
                                case 5 -> Math.nextDown(1f);
                                case 7 -> Float.MIN_VALUE;
                                default -> (step % 29) / 29f;
                            };
                            blend.invoke(target, frame, (frame + 1) % sheet.count, fraction);
                        }
                        if (!timed || step % 64 >= 62)
                            for (int i = 0; i < sheet.saved.length; i++) trace.data.write(target.getImageData(i));
                    }
                long elapsed = System.nanoTime() - start;
                if (timed) System.out.println("FRAMES " + pass + " " + elapsed + " " + trace.finish());
                else trace.report("frames-" + sheets.size());
            }
        } finally {
            for (Sheet sheet : sheets) sheet.restore();
        }
    }
}
