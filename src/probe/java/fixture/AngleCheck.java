package fixture;

import java.io.File;
import java.util.*;
import java.awt.image.BufferedImage;
import java.security.MessageDigest;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.core.block.*;
import net.minecraft.core.world.pos.TilePos;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL41;

/** Deterministic camera turns with a supported opaque mesh, glass, glow, slabs and fences. */
final class AngleCheck {
    static void run(Minecraft mc) throws Exception {
        var w=mc.currentWorld;
        int width=mc.gameWindow.getWidthPixels(), height=mc.gameWindow.getHeightPixels();
        var pixels=BufferUtils.createByteBuffer(width*height*4);
        var hash=MessageDigest.getInstance("SHA-256");
        var seen=new HashSet<String>();
        var dirty=(List<?>)Scenario.field(mc.renderGlobal,"dirtyChunks");
        TilePos pos=new TilePos();
        for (int x=-5;x<=21;x++) for (int z=-5;z<=21;z++) {
            int dx=x-8, dz=z-8, d=Math.max(Math.abs(dx),Math.abs(dz));
            if (d<=3) continue;
            w.setBlockTypeNotify(pos.set(x,91,z), ((x^z)&2)==0 ? Blocks.STONE : Blocks.BASALT);
            if (d==13) {
                for (int h=92;h<=97+Math.floorMod(x+2*z,4);h++)
                    w.setBlockTypeNotify(pos.set(x,h,z), ((x+z+h)&3)==0 ? Blocks.DIRT : Blocks.GRANITE);
            }
            if (d==9 && ((x+z)&1)==0) {
                w.setBlockTypeNotify(pos.set(x,92,z), Blocks.GLOWSTONE);
                for (int h=93;h<=96;h++) w.setBlockTypeNotify(pos.set(x,h,z),Blocks.GLASS);
            }
            if (d==6) w.setBlockTypeNotify(pos.set(x,92,z), (x+z)%3==0 ? Blocks.FENCE_PLANKS_OAK : Blocks.SLAB_COBBLE_STONE);
        }
        long end=System.nanoTime()+30_000_000_000L;
        for (int turn=0;turn<8;++turn) {
            if (turn==4) {
                for (int x=-4;x<=20;x++) w.setBlockTypeNotify(pos.set(x,96,-5),Blocks.GLASS);
            }
            int yaw=45*turn;
            mc.thePlayer.moveTo(8.5,93,8.5,yaw,12);
            mc.thePlayer.yRotO=yaw;
            mc.thePlayer.xRotO=12;
            while (w.updatingLighting()) if (System.nanoTime()>end) throw new AssertionError("angle lighting timeout");
            while (!dirty.isEmpty()) {
                mc.renderGlobal.updateDirtyChunks(mc.activeCamera);
                if (System.nanoTime()>end) throw new AssertionError("angle mesh timeout");
            }
            // Cover a complete rotating visibility cycle before capturing.
            for (int i=0;i<20;i++) Checks.settle(mc);
            if (!dirty.isEmpty() || w.getLightingEngine().pendingUpdates()!=0)
                throw new AssertionError("angle work left over");
            GL41.glReadPixels(0,0,width,height,GL41.GL_RGBA,GL41.GL_UNSIGNED_BYTE,pixels.clear());
            hash.update(pixels.duplicate());
            String result=HexFormat.of().formatHex(hash.digest());
            if (!seen.add(result)) throw new AssertionError("identical views");
            System.out.println("CHECK angle-"+yaw+" "+result);
            var image=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);
            for (int y=height-1;y>=0;y--) for (int x=0;x<width;x++) {
                int rgb=(pixels.get()&255)<<16 | (pixels.get()&255)<<8 | (pixels.get()&255);
                pixels.get();
                image.setRGB(x,y,rgb);
            }
            ImageIO.write(image,"png",new File("angle-"+yaw+".png"));
        }
    }
}
