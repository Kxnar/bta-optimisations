package dev.kxnar.bta;

import java.util.*;
import it.unimi.dsi.fastutil.ints.Int2IntArrayMap;
import java.util.concurrent.*;
import net.minecraft.core.block.Blocks;
import net.minecraft.core.util.helper.MathHelper;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.*;

/** The first seven overworld ore loops use a private Random and fixed-size
 * ellipsoids. Predict only their geometry. Keep every test, write, callback
 * and RNG advance, including repeated coordinates, on the decorating thread. */
public final class Veins extends Random {
    private static final ThreadPoolExecutor POOL=new ThreadPoolExecutor(0,2,3,TimeUnit.SECONDS,
            new SynchronousQueue<>(),r->{
                var thread=new Thread(null,r,"BTA vein geometry",0,false);
                thread.setDaemon(true);
                return thread;
            });
    private static final boolean AUDIT=Boolean.getBoolean("btaopt.audit");
    private static int applied;
    private long origin;
    private int draws,index;
    private Group plan,variants;
    private static final boolean OVERLAP=!Boolean.getBoolean("btaopt.disable.veinOverlap");
    private static final boolean PROFILE=Boolean.getBoolean("btaopt.vkProfile");
    private static long direct,prepared,waits,waitNs;

    static String stats() {
        return "VEIN_PLAN ready="+prepared+" live="+direct+" waits="+waits+" wait_ns="+waitNs;
    }

    // Publish complete ellipsoids in draw order. The owner can place the
    // next vein itself if a worker is still filling the following prefix.
    // Both lanes retire at their original decoration group boundaries.
    private static final class Group {
        final Path[] results;
        final CompletableFuture<Void> done;
        volatile int published;
        boolean valid=true;
        Group(long seed,int skip,int x,int y,int z,int min,int range,boolean variants) {
            int n=0;
            for (int k=variants?2:0;k<(variants?7:2);k++) n+=attempts(k,range);
            results=new Path[n];
            done=CompletableFuture.runAsync(()->predict(this,seed,skip,x,y,z,min,range,variants),POOL);
        }

        Path take(int i) {
            if (i<0 || i>=results.length) return null;
            if (i+1==results.length || !OVERLAP && !done.isDone()) {
                long started=PROFILE && !done.isDone()?System.nanoTime():0;
                try { done.join(); }
                catch (CompletionException bad) {
                    valid=false;
                    if (AUDIT || bad.getCause() instanceof Error) throw bad;
                }
                if (started!=0) { waits++;waitNs+=System.nanoTime()-started; }
            }
            return valid && published>i?results[i]:null;
        }
    }
    private int split;
    private static final int[] ATTEMPTS={20,10,20,20,2,8,1}, LENGTHS={32,32,16,8,8,7,7}, DIVISORS={1,1,1,2,4,8,8};

    public Veins(long seed) { super(seed); }

    @Override public synchronized void setSeed(long seed) {
        super.setSeed(seed);
        origin=seed;
        draws=index=0;
        plan=variants=null;
    }

    @Override protected int next(int bits) {
        draws++;
        return super.next(bits);
    }

    // The worker uses only a private JDK Random replayed to the exact raw
    // draw count (including rejection sampling) and primitive parameters.
    private static int attempts(int ore,int range) {
        return (int)Math.ceil(ATTEMPTS[ore]*(range/128f));
    }

    // The second worker skips only the raw geometry draws of the first
    // group. Replay bounded random requests exactly, including rejections.
    private static void predict(Group group,long seed,int skip,int x,int y,int z,int min,int range,boolean variants) {
        Veins copy=new Veins(seed);
        for (int i=0;i<skip;i++) copy.nextInt();
        int from=variants?2:0,stop=variants?7:2;
        int baseX=x&~15,baseZ=z&~15,j=0;
        for (int k=0;k<stop;k++) {
            int length=LENGTHS[k];
            for (int i=0;i<attempts(k,range);i++) {
                if (k!=0 || i!=0) {
                    x=baseX+copy.nextInt(16);
                    y=min+copy.nextInt(range/DIVISORS[k]);
                    z=baseZ+copy.nextInt(16);
                }
                if (k<from || k==0 && i==0) {
                    copy.nextFloat();
                    copy.nextInt(3);
                    copy.nextInt(3);
                    for (int q=0;q<=length;q++) copy.nextDouble();
                    if (k>=from) j++; // The first path is placed by BTA.
                } else {
                    group.results[j]=new Path(copy,x,y,z,length);
                    group.published=++j;
                }
            }
        }
    }

    public boolean tryPlace(World world,TilePosc pos,int ore,int length,Int2IntArrayMap map) {
        if (index==0) {
            index++;
            int min=world.getWorldType().getMinY(world);
            int range=world.getWorldType().getMaxY(world)+1-min;
            if (range<8 || range>256 || draws>100000 || length!=32) return false;
            int x=pos.x(),y=pos.y(),z=pos.z(),skip=draws;
            long seed=origin;
            split=attempts(0,range)+attempts(1,range);
            try {
                plan=new Group(seed,skip,x,y,z,min,range,false);
                variants=new Group(seed,skip,x,y,z,min,range,true);
            }
            catch (RejectedExecutionException busy) { /* ordinary first and following veins */ }
            return false;
        }
        int request=index++;
        if (request==split) {
            plan=variants;
            variants=null;
        }
        if (plan==null) return false;
        int i=request<split?request:request-split;
        Path path=plan.take(i);
        if (path==null) {
            if (PROFILE) direct++;
            return false;
        }
        if (path.end.length!=length+1 || path.start!=draws || path.x!=pos.x() || path.y!=pos.y() || path.z!=pos.z()) {
            plan.valid=false;
            if (AUDIT) throw new AssertionError("vein stream divergence");
            return false;
        }
        path.place(this,world,ore,map);
        if (PROFILE) prepared++;
        if (i+1==plan.results.length) plan=null;
        if (AUDIT && ++applied==100) System.out.println("AUDIT ordered parallel veins=100");
        return true;
    }

    static final class Path {
        final int x,y,z,start;
        final int[] end;
        int size;
        short[] cells;

        Path(Veins random,int x,int y,int z,int length) {
            end=new int[length+1];
            cells=new short[length==32?256:32];
            this.x=x;this.y=y;this.z=z;
            start=random.draws;
            float angle=random.nextFloat()*(float)Math.PI;
            float dx=MathHelper.sin(angle)*length/8f,dz=MathHelper.cos(angle)*length/8f;
            double ax=(x+8)+dx,bx=(x+8)-dx,az=(z+8)+dz,bz=(z+8)-dz;
            double ay=y+random.nextInt(3)+2,by=y-random.nextInt(3)+2;
            for (int i=0;i<=length;i++) {
                double width=random.nextDouble()*length/16;
                double radius=((MathHelper.sin(i*(float)Math.PI/length)+1f)*width+1)/2;
                sphere(ax+(bx-ax)*i/length,ay+(by-ay)*i/length,az+(bz-az)*i/length,radius);
                end[i]=size;
            }
        }

        private void sphere(double cx,double cy,double cz,double radius) {
            int x1=MathHelper.floor(cx+radius),y1=MathHelper.floor(cy+radius),z1=MathHelper.floor(cz+radius);
            for (int a=MathHelper.floor(cx-radius);a<=x1;a++) {
                double u=(a+0.5-cx)/radius;
                if (u*u>=1) continue;
                for (int b=MathHelper.floor(cy-radius);b<=y1;b++) {
                    double v=(b+0.5-cy)/radius;
                    double uv=u*u+v*v;
                    if (uv>=1) continue;
                    for (int c=MathHelper.floor(cz-radius);c<=z1;c++) {
                        double w=(c+0.5-cz)/radius;
                        if (uv+w*w>=1) continue;
                        int dx=a-x+8,dy=b-y+8,dz=c-z+8;
                        if (((dx|dy|dz)&~31)!=0) throw new IllegalStateException("vein offset");
                        if (size==cells.length) cells=Arrays.copyOf(cells,size*2);
                        cells[size++]=(short)(dx|dy<<5|dz<<10);
                    }
                }
            }
        }

        void place(Random rng,World world,int ore,Int2IntArrayMap map) {
            rng.nextFloat();
            rng.nextInt(3);
            rng.nextInt(3);
            TilePos pos=new TilePos();
            int offset=0;
            for (int limit:end) {
                rng.nextDouble();
                while (offset<limit) {
                    int code=cells[offset++];
                    pos.set(x+(code&31)-8,y+((code>>>5)&31)-8,z+(code>>>10)-8);
                    var block=world.getBlockType(pos);
                    if (block==Blocks.AIR) continue;
                    int id=block.id();
                    if (map!=null) {
                        if (map.containsKey(id)) world.setBlockType(pos,Blocks.blocksList[map.get(id)]);
                    } else if (id==Blocks.STONE.id() || id==Blocks.COBBLE_NETHERRACK.id()
                            || id==Blocks.BASALT.id() || id==Blocks.LIMESTONE.id() || id==Blocks.GRANITE.id())
                        world.setBlockType(pos,Blocks.blocksList[ore]);
                }
            }
        }
    }
}
