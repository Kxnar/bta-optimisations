package btaoptimisations.save;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class NbtLightPagesTest {
    @Test
    void everyPairOfLightLevelsComesBack() {
        byte[] raw = new byte[4096], sky = new byte[2048], block = new byte[2048];
        for (int group = 0; group < 32; group++) {
            for (int i = 0; i < 2048; i++) {
                int pair = group * 2048 + i;
                raw[i * 2] = (byte) pair;
                raw[i * 2 + 1] = (byte) (pair >>> 8);
            }
            NbtLightPages.separate(raw, sky, block);
            for (int i = 0; i < 2048; i++) {
                assertTrue(((sky[i] & 15) << 4 | (block[i] & 15)) == (raw[2 * i] & 255));
                assertTrue(((sky[i] & 240) | ((block[i] & 240) >>> 4)) == (raw[2 * i + 1] & 255));
            }
        }
    }
}
