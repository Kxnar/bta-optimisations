package fixture;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.*;
import net.minecraft.client.player.controller.PlayerControllerSP;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.world.pos.TilePos;
import org.lwjgl.opengl.GL41;

/** Time actual pause input through rendering and swapping the first complete title frame. */
public final class QuitTrial {
    private static final boolean ENABLED=Boolean.getBoolean("fixture.quitTrial");
    private static int phase;
    private static long opened,clicked,returned,deadline;
    private static boolean idleOnReturn;
    private static Thread generator;

    private static int edits(Minecraft mc,boolean read) {
        int count=0;
        for (int x=-4;x<=4;x++) for (int z=-4;z<=4;z++) {
            var pos=new TilePos(x*16+8,208+((x+3*z)&7),z*16+8);
            var marker=((x^z)&1)==0 ? Blocks.BASALT : Blocks.STONE;
            if (read) {
                if (mc.currentWorld.getBlockType(pos)!=marker) throw new AssertionError("lost quit edit "+count);
            } else if (!mc.currentWorld.setBlockTypeNotify(pos,marker)) throw new AssertionError("quit edit "+count);
            count++;
        }
        return count;
    }

    public static void open(Minecraft mc) throws Exception {
        if (!ENABLED || phase!=0) throw new AssertionError("unexpected quit test");
        generator=(Thread)Scenario.field(mc.currentWorld.getChunkProvider(),"genThread");
        if (edits(mc,false)!=81) throw new AssertionError("edit count");
        GL41.glFinish();
        deadline=System.nanoTime()+30_000_000_000L;
        phase=1;
        opened=System.nanoTime();
        mc.displayScreen(new ScreenPause());
    }

    public static void rendered(Object screen) {
        if (phase==1 && screen instanceof ScreenPause) phase=2;
        if (phase==4 && screen instanceof ScreenMainMenu) phase=5;
    }

    public static void afterSwap() {
        if (phase==0 || phase==3 || phase==6) return;
        var mc=Minecraft.getMinecraft();
        try {
            if (System.nanoTime()>deadline) throw new AssertionError("quit transition timeout");
            if (phase==2) {
                phase=3;
                var pause=(ScreenPause)mc.currentScreen;
                ButtonElement button=pause.buttons.stream().filter(b->b.id==1).findFirst().orElseThrow();
                if (!button.enabled || !button.visible) throw new AssertionError("save button disabled");
                int x=button.xPosition+button.width/2, y=button.yPosition+button.height/2;
                GL41.glFinish();
                clicked=System.nanoTime();
                pause.mouseClicked(x,y,0);
                returned=System.nanoTime();
                idleOnReturn=Scenario.writesIdle() && !generator.isAlive();
                if (!(mc.currentScreen instanceof ScreenMainMenu) || mc.currentWorld!=null)
                    throw new AssertionError("save and quit did not reach menu");
                phase=4;
            } else if (phase==5) {
                phase=6;
                GL41.glFinish();
                long title=System.nanoTime();
                if (!(mc.currentScreen instanceof ScreenMainMenu) || mc.currentWorld!=null)
                    throw new AssertionError("wrong title frame");
                boolean idle=Scenario.writesIdle() && !generator.isAlive();
                generator.join(5000);
                while (!Scenario.writesIdle() && System.nanoTime()<deadline) Thread.sleep(1);
                if (generator.isAlive() || !Scenario.writesIdle()) throw new AssertionError("background close");
                long start=System.nanoTime();
                mc.playerController=new PlayerControllerSP(mc);
                mc.startWorld("Trial");
                mc.displayScreen(null);
                int count=edits(mc,true);
                long end=System.nanoTime();
                System.out.println("QUIT open="+(title-opened)+" click="+(title-clicked)+" return="+(returned-clicked)
                        +" idleReturn="+idleOnReturn+" idleTitle="+idle+" reopen="+(end-start)+" edits="+count);
                mc.shutdown();
            }
        } catch (Throwable error) {
            phase=6;
            error.printStackTrace();
            mc.shutdown();
        }
    }
}
