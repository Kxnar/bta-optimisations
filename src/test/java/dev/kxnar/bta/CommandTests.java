package dev.kxnar.bta;

import java.nio.*;
import java.util.Random;

final class CommandTests {
    static void run() {
        var rng=new Random(3876);
        for (int n : new int[]{0,1,4,17,64,255,8192}) {
            var positions=IntBuffer.allocate(n+5).position(5);
            var counts=IntBuffer.allocate(n+3).position(3);
            var output=ByteBuffer.allocateDirect(16*n).order(ByteOrder.nativeOrder()).asIntBuffer();
            for (int i=0;i<n;i++) {
                positions.put(5+i,rng.nextInt(20000000));
                counts.put(3+i,rng.nextInt(30000));
            }
            assert IndirectCommands.pack(output,positions.asReadOnlyBuffer(),counts.asReadOnlyBuffer());
            assert positions.position()==5 && counts.position()==3 && output.remaining()==n*4;
            for (int i=0;i<n;i++) {
                assert output.get()==counts.get(3+i);
                assert output.get()==1;
                assert output.get()==positions.get(5+i);
                assert output.get()==0;
            }
            if (n==0) continue;
            assert !IndirectCommands.pack(IntBuffer.allocate(n*4-1),positions,counts);
            positions.put(5,-1);
            assert !IndirectCommands.pack(output,positions,counts);
            assert !IndirectCommands.pack(output,positions.position(6),counts);
        }
        System.out.println("Ordered indirect commands, shifted input cursors and invalid range fallback passed");
    }
}
