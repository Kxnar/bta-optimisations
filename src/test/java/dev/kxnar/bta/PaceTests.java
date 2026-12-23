package dev.kxnar.bta;

import java.util.Random;

/** Ticks that a long frame has missed: all of them happen, but not all at once. */
final class PaceTests {
    static void run() {
        // Five at once.
        int[] begun=new int[8];
        for (int i=0;i<8;i++) begun[i]=Slices.due(i==0?5:0,true);
        int most=0,sum=0;
        for (int n:begun) { most=Math.max(most,n); sum+=n; }
        if (sum!=5 || most>2 || begun[7]!=0) throw new AssertionError(java.util.Arrays.toString(begun));

        // Whatever the frames are like, no tick is lost or added, and none begins before its time.
        var random=new Random(7);
        long asked=0,done=0;
        for (int frame=0;frame<100_000;frame++) {
            // Never so many that the original would leave some out as well.
            int due=random.nextInt(10)==0?random.nextInt(4):0;
            asked+=due;
            int now=Slices.due(due,true);
            done+=now;
            if (now<0 || done>asked || asked-done>10) throw new AssertionError("asked "+asked+" done "+done);
        }
        for (int i=0;i<10;i++) done+=Slices.due(0,true);
        if (done!=asked) throw new AssertionError("asked "+asked+" done "+done);

        // On a server the original decides, and gets what was still owed.
        Slices.due(4,true);
        if (Slices.due(1,false)!=4 || Slices.due(0,true)!=0) throw new AssertionError("owed ticks were lost");
        System.out.println("Pacing of ticks after long frames passed");
    }
}
