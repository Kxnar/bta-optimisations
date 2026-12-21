package dev.kxnar.bta;

import net.minecraft.client.Minecraft;
import net.minecraft.client.render.LoadingScreenRenderer;
import net.minecraft.client.world.WorldClient;

/**
 * One exclusive pre-player owner. The client services the real loading
 * screen while this thread prepares the world. No tick, camera or render
 * listener may run against it until join has returned ownership.
 */
public final class SpawnSession implements Runnable {
    public interface Guard { boolean btaopt$detached(); }

    private final WorldClient world;
    private final StreamProvider provider;
    private final SpawnReads reads;
    private final int x,z;
    private volatile int progress;
    private volatile boolean cancelled;
    private Throwable failure;
    private int visited,passes;

    private SpawnSession(WorldClient world,StreamProvider provider,SpawnReads reads) {
        this.world=world;
        this.provider=provider;
        this.reads=reads;
        var spawn=world.getSpawnPoint();
        x=spawn.x;
        z=spawn.z;
    }

    public static boolean prepare(Minecraft client,String title,SpawnReads reads) {
        var world=client.currentWorld;
        var screen=client.loadingScreen;
        if (client.thePlayer!=null || world==null || world.getClass()!=WorldClient.class
                || world.isClientSide || world.findingSpawnPoint || !world.players.isEmpty()
                || !(world instanceof Guard guard) || !guard.btaopt$detached()
                || !(world.getChunkProvider() instanceof StreamProvider provider) || !provider.owns()
                || !(world.getLightingEngine() instanceof LocalLighting)
                || screen==null || screen.getClass()!=LoadingScreenRenderer.class || GpuTerrain.ENABLED
                || Boolean.getBoolean("btaopt.disable.spawnSession")) return false;
        screen.updateLoadingBackground(world.dimension);
        screen.progressStartNoAbort(title);
        screen.progressStage("Building terrain");
        var session=new SpawnSession(world,provider,reads);
        provider.setCurrentChunkOver(session.x>>4,session.z>>4);
        session.transfer(screen);
        screen.progressStage("Simulating world for a bit...");
        screen.progressStop();
        world.dropOldChunks();
        return true;
    }

    private void transfer(LoadingScreenRenderer screen) {
        var worker=new Thread(null,this,"BTA spawn session",0,false);
        var client=Thread.currentThread();
        boolean interrupted=false,lighting=false;
        provider.handoff(client,worker);
        try {
            worker.start();
            while (worker.isAlive()) {
                int value=progress;
                if (value>=100 && !lighting) {
                    screen.progressStage("Updating Lights");
                    lighting=true;
                }
                screen.progressStagePercentage(lighting?value-100:value);
                try { worker.join(16); }
                catch (InterruptedException signal) { interrupted=true; }
            }
        } finally {
            cancelled=true;
            while (worker.isAlive()) try { worker.join(); }
            catch (InterruptedException signal) { interrupted=true; }
            provider.handoff(worker,client);
            if (interrupted) client.interrupt();
        }
        if (failure instanceof Error error) throw error;
        if (failure instanceof RuntimeException error) throw error;
        if (failure!=null) throw new IllegalStateException("Spawn preparation failed",failure);
        if (!lighting) screen.progressStage("Updating Lights");
        System.out.println("SPAWN_SESSION columns="+visited+" light_passes="+passes+
                " pending="+world.getLightingEngine().pendingUpdates());
    }

    @Override public void run() {
        try {
            if (reads!=null) reads.bind();
            provider.beginEntry();
            var stream=(FrameStream)(Object)provider;
            // Outside the forced square only resident and last-query hits
            // can have effects. Keep those probes in their exact relative order.
            for (int i=-8;i<=8;i++) for (int j=-8;j<=8;j++) {
                if (cancelled) return;
                int bx=x+16*i,bz=z+16*j;
                if (stream.btaopt$emptyProbe(bx>>4,bz>>4)) continue;
                world.getBlockId(bx,64,bz);
                progress=Math.min(99,++visited*100/25);
            }
            progress=100;
            int count=world.getLightingEngine().pendingUpdates();
            while (!cancelled && world.updatingLighting()) {
                passes++;
                progress=count==0?200:100+Math.min(passes,count)*100/count;
                if (passes>=10000) throw new IllegalStateException("Spawn light queue did not drain");
            }
        } catch (Throwable error) { failure=error; }
        // A fresh Thread owns its local scratch and read binding. Thread
        // termination discards both. The client resumes the same read scope.
    }
}
