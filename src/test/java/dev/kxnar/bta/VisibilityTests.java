package dev.kxnar.bta;

import java.util.Random;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;

final class VisibilityTests {
    static void run() {
        byte[] air=new byte[4096];
        int[] fifo=new int[4096];
        assert java.util.Arrays.equals(SectionGraphCheck.links(air,0,fifo),new int[6]);
        // A tunnel cut in two reaches each end without connecting those faces.
        for (int x=0;x<16;x++) air[0x880+x]=1;
        air[0x888]=0;
        assert java.util.Arrays.equals(SectionGraphCheck.links(air,0,fifo),new int[]{1,2,0,0,0,0});
        air[0x888]=1;
        assert java.util.Arrays.equals(SectionGraphCheck.links(air,0,fifo),new int[]{3,3,0,0,0,0});
        java.util.Arrays.fill(air,(byte)1);
        for (int faces:SectionGraphCheck.links(air,0,fifo)) assert faces==63;
        var rng=new Random(508);
        var graph=new VisibilityGraph();
        int rejects=0;
        for (int view=0;view<128;view++) {
            var matrix=new Matrix4f().perspective(.1f+rng.nextFloat()*2,1.6f,.05f,512)
                    .rotateXYZ(rng.nextFloat()*6,rng.nextFloat()*6,rng.nextFloat()*6);
            var planes=new FrustumIntersection(matrix);
            graph.reset();
            for (int i=0;i<4096;i++) {
                float x=rng.nextInt(1024)-512,y=rng.nextInt(256)-128,z=rng.nextInt(1024)-512;
                float r=i%4==0 ? 28 : i%4==1 ? 300 : rng.nextFloat()*4;
                if (graph.reject(planes,x,y,z,x+r,y+r,z+r)) {
                    assert !planes.testAab(x,y,z,x+r,y+r,z+r);
                    rejects++;
                }
            }
            assert !graph.reject(planes,Float.NaN,0,0,1,1,1);
            assert !graph.reject(planes,0,0,0,-1,1,1);
        }
        assert rejects>10000;
        System.out.println("Visibility parents and 524288 live leaf comparisons passed");
    }
}
