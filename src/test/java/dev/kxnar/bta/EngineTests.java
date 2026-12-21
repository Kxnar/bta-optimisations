package dev.kxnar.bta;

import java.util.*;
import net.minecraft.core.enums.LightLayer;
import net.minecraft.core.world.World;
import net.minecraft.core.world.lighting.LightingEngineLegacy;

/** No live world or device. */
abstract class EngineTests extends LightingEngineLegacy {
    private EngineTests(World world) { super(world); }
    static void run() throws Exception {
        if (System.getProperty("os.name").equals("Linux")) {
            var path=java.nio.file.Path.of("test.region");
            java.nio.file.Files.write(path,new byte[]{12,4});
            SaveReceipt.force(path,false);
            SaveReceipt.force(path.toAbsolutePath().getParent(),true);
            assert java.nio.file.Files.size(path)==2;
            java.nio.file.Files.delete(path);
            try { SaveReceipt.force(path,false); throw new AssertionError("created missing save"); }
            catch (java.nio.file.NoSuchFileException expected) { }
        }
        Random random=new Random(8123);
        var stack=new LightStack.Queue();
        List<LightUpdate> reference=new ArrayList<>();
        for (int i=0;i<20000;i++) {
            int x=random.nextInt(64000001)-32000000,z=random.nextInt(64000001)-32000000;
            int y=random.nextInt(2048)-1024;
            long p=LightStack.pack(x,y,z);
            assert LightStack.x(p)==x && LightStack.y(p)==y && LightStack.z(p)==z;
            if (i%37==0) x=Integer.MIN_VALUE;
            LightLayer layer=random.nextBoolean()?LightLayer.Sky:LightLayer.Block;
            reference.add(new LightUpdate(layer,x,y,z,x+3,y+1,z+1));
            stack.add(new LightUpdate(layer,x,y,z,x+3,y+1,z+1));
            int j=i-random.nextInt(Math.min(i+1,12));
            stack.get(j).maxY++;
            reference.get(j).maxY++;
        }
        stack.subList(0,9017).clear();
        reference.subList(0,9017).clear();
        while (!stack.isEmpty()) {
            int i=stack.size()-1;
            LightUpdate a=stack.remove(i),b=reference.remove(i);
            assert a.layer==b.layer && a.minX==b.minX && a.minY==b.minY && a.minZ==b.minZ
                    && a.maxX==b.maxX && a.maxY==b.maxY && a.maxZ==b.maxZ;
        }
        int[] opacity={0,1,2,15,255};
        for (int t=0;t<100;t++) {
            short[][] cells=new short[16][];
            for (int i=0;i<t%17;i++) {
                cells[i]=new short[4096];
                for (int j=0;j<1000;j++) cells[i][random.nextInt(4096)]=(short)random.nextInt(5);
            }
            byte[][] actual=Columns.initialSky(cells,opacity);
            for (int i=0;i<256;i++) {
                int level=15;
                for (int y=255;y>=0;y--) {
                    int j=y/16,k=(y%16)*256+i;
                    if (cells[j]!=null) level=Math.max(0,level-opacity[cells[j][k]]);
                    assert (actual[j]==null?0:actual[j][k]&255)==(y==0?0:level*16);
                }
            }
        }
        for (int i=0;i<100;i++) {
            long seed=random.nextLong();
            Random plain=new Random(seed),track=new Veins(seed);
            for (int j=0;j<1000;j++) {
                if (j==500) { plain.setSeed(-seed); track.setSeed(-seed); }
                assert plain.nextLong()==track.nextLong();
                assert plain.nextInt(1034567891)==track.nextInt(1034567891);
                assert plain.nextDouble()==track.nextDouble();
            }
        }
        System.out.println("Packed light order, 6553600 sky cells and decorator random streams passed");
    }
}
