package dev.kxnar.bta.site;

import dev.kxnar.bta.*;
import java.util.*;
import net.minecraft.client.option.GameSettings;
import net.minecraft.core.world.chunk.*;
import net.minecraft.core.world.data.ChunkUnsignedByteArray;

/**
 * Keeps the arrays of columns that have left memory for those that come next.
 *
 * Blocks, data, light and biomes are most of what a world has on the heap. Java
 * copies every new object that is still in use when it collects garbage, twice
 * or more, and the game stands still for that long. An array that is used again
 * has been copied long ago. The first ones are made on the title screen.
 *
 * A column only gives its arrays away once nobody can hold them any more: it is
 * out of the pipeline, its save has been written, and every worker, frame and
 * tick that began before all that has ended. See {@link #ripe}.
 */
public final class Stock {
    private Stock() {}

    private static final boolean OFF=Boolean.getBoolean("btaopt.disable.stock"),AUDIT=Boolean.getBoolean("btaopt.audit");
    /** Not a block, light level or temperature that BTA would write. */
    private static final short POISON=0x2aaa;
    private static final byte VENOM=0x5a;

    private static final int SHORTS=0,PAGES=1,BIOMES=2,CLIMATES=3;
    private static final int[] SIZE={8208,4112,528,2064};
    /** How many a column has. The number of filled sections depends on the terrain, this is typical. */
    private static final int[] PER_COLUMN={9,8,16,3};
    private static final class Shelf {
        final int kind;
        final ArrayList<Object> free=new ArrayList<>();
        /** Those that this world uses. */
        int out;
        long taken,made,surplus;
        Shelf(int kind) { this.kind=kind; }
    }
    private static final Shelf[] shelves={new Shelf(SHORTS),new Shelf(PAGES),new Shelf(BIOMES),new Shelf(CLIMATES)};

    /** How many columns the heap has room for. A part of it, because the rest of the game needs some too. */
    private static final int MOST=(int)Math.min(1<<20,Runtime.getRuntime().maxMemory()*3/10/bytes());
    private static int bytes() {
        int sum=0;
        for (int i=0;i<4;i++) sum+=SIZE[i]*PER_COLUMN[i];
        return sum;
    }
    private static volatile int columns=wanted(12);

    /** Columns with terrain at this render distance, and some more for those that leave late. */
    private static int wanted(int distance) {
        int side=2*(distance+1+Pipeline.RAW_RING)+1;
        return OFF?0:Math.min(MOST,side*side*5/4);
    }

    // ---- Taking.

    private static Object take(int kind) {
        var shelf=shelves[kind];
        Object found=null;
        synchronized (shelf) {
            shelf.out++;
            shelf.taken++;
            if (!shelf.free.isEmpty()) found=shelf.free.remove(shelf.free.size()-1);
            else shelf.made++;
        }
        if (AUDIT && found!=null) check(found);
        return found;
    }

    /** All zero, unless the caller writes every cell. */
    public static short[] blocks(boolean clear) {
        var a=(short[])take(SHORTS);
        if (a==null) return new short[4096];
        if (clear) Arrays.fill(a,(short)0);
        return a;
    }
    public static byte[] page(boolean clear) {
        var a=(byte[])take(PAGES);
        if (a==null) return new byte[4096];
        if (clear) Arrays.fill(a,(byte)0);
        return a;
    }
    public static byte[] copy(byte[] page) {
        if (page.length!=4096) return page.clone();
        var a=page(false);
        System.arraycopy(page,0,a,0,4096);
        return a;
    }
    public static ChunkUnsignedByteArray data() { return new ChunkUnsignedByteArray(16,16,16,page(true)); }

    /** Moves what a new column holds into arrays from here. It has to belong to the calling thread alone. */
    static void settle(Chunk chunk) {
        if (OFF || chunk.getClass()!=Chunk.class) return;
        for (int i=0;i<16;i++) {
            var section=chunk.getSection(i);
            if (section.getClass()!=ChunkSection.class || section.biome.length!=512) continue;
            var biome=(byte[])take(BIOMES);
            if (biome==null) continue;
            System.arraycopy(section.biome,0,biome,0,512);
            section.biome=biome;
        }
        chunk.temperature=climate(chunk.temperature);
        chunk.humidity=climate(chunk.humidity);
        chunk.variety=climate(chunk.variety);
    }
    private static double[] climate(double[] from) {
        if (from==null || from.length!=256) return from;
        var a=(double[])take(CLIMATES);
        if (a==null) return from;
        System.arraycopy(from,0,a,0,256);
        return a;
    }

    /** The same for one that was read from a file, whose blocks are new as well. */
    static void settleLoaded(Chunk chunk) {
        if (OFF || chunk.getClass()!=Chunk.class) return;
        settle(chunk);
        for (int i=0;i<16;i++) {
            var section=chunk.getSection(i);
            if (section.getClass()!=ChunkSection.class) continue;
            if (section.blocks!=null && section.blocks.length==4096) {
                var a=blocks(false);
                System.arraycopy(section.blocks,0,a,0,4096);
                section.blocks=a;
            }
            var data=section.data;
            if (data!=null && data.getClass()==ChunkUnsignedByteArray.class && data.data!=null && data.data.length==4096)
                section.data=new ChunkUnsignedByteArray(16,16,16,copy(data.data));
            if (section.lightData!=null && section.lightData.length==4096 && !SharedLight.shared(section.lightData))
                section.lightData=copy(section.lightData);
        }
    }

    // ---- Giving back.

    /** Only for what nobody else has seen yet. */
    static void give(byte[] page) { put(PAGES,page); }

    private static void put(int kind,Object array) {
        if (OFF) return;
        if (AUDIT) spoil(array);
        var shelf=shelves[kind];
        synchronized (shelf) {
            // There may be more than were taken, because other code also makes some.
            shelf.out=Math.max(0,shelf.out-1);
            if (shelf.out+shelf.free.size()<columns*PER_COLUMN[kind]) shelf.free.add(array);
            else shelf.surplus++;
        }
    }

    private static final byte[] NOWHERE=new byte[512];
    private static final double[] NEVER=new double[256];
    static {
        Arrays.fill(NOWHERE,(byte)-1);
        Arrays.fill(NEVER,Double.NEGATIVE_INFINITY);
    }

    /** Leaves an empty column. */
    private static void strip(Chunk chunk) {
        if (chunk.getClass()!=Chunk.class) return;
        for (int i=0;i<16;i++) {
            var section=chunk.getSection(i);
            if (section.getClass()!=ChunkSection.class) continue;
            var blocks=section.blocks;
            var data=section.data;
            var light=section.lightData;
            var biome=section.biome;
            section.blocks=null;
            section.data=null;
            section.lightData=null;
            section.biome=NOWHERE;
            if (blocks!=null && blocks.length==4096) put(SHORTS,blocks);
            if (data!=null && data.getClass()==ChunkUnsignedByteArray.class && data.data!=null && data.data.length==4096) put(PAGES,data.data);
            if (light!=null && light.length==4096 && !SharedLight.shared(light)) put(PAGES,light);
            if (biome!=null && biome.length==512 && biome!=NOWHERE) put(BIOMES,biome);
        }
        double[] a=chunk.temperature,b=chunk.humidity,c=chunk.variety;
        chunk.temperature=chunk.humidity=chunk.variety=NEVER;
        for (var climate:new double[][]{a,b,c}) if (climate!=null && climate.length==256 && climate!=NEVER) put(CLIMATES,climate);
    }

    /** What a column gave up and when, in the order of time. */
    static final class Left {
        final int x,z;
        private final Chunk chunk;
        private final byte[][] pages;
        private final long since=System.nanoTime();
        Left(int x,int z,Chunk chunk,byte[][] pages) {
            this.x=x;
            this.z=z;
            this.chunk=chunk;
            this.pages=pages;
        }
        /** Again, for one that is still being saved. */
        Left(Left other) { this(other.x,other.z,other.chunk,other.pages); }
        /** Whether everybody who may have come across it has finished what they were doing. */
        boolean ripe(long quiet) { return quiet-since>0; }
        void collect() {
            if (chunk!=null) strip(chunk);
            if (pages!=null) for (byte[] page:pages) if (page!=null) put(PAGES,page);
        }
    }
    static boolean on() { return !OFF; }

    /** Columns of a world that has been left. Another one may use their arrays. */
    private static final ArrayDeque<Left> strays=new ArrayDeque<>();
    static void leave(Collection<Pipeline.Cell> cells) {
        if (OFF) return;
        synchronized (strays) {
            for (var cell:cells) if (cell.chunk!=null) strays.add(new Left(cell.x,cell.z,cell.chunk,null));
        }
    }
    /** Takes back the arrays of a few of them. */
    static void reuse(long quiet) {
        for (int i=0;i<4;i++) {
            Left first;
            synchronized (strays) {
                first=strays.peek();
                if (first==null || !first.ripe(quiet) || SaveBatch.mentions(first.x,first.z) || FinalWrites.busy()) return;
                strays.poll();
            }
            first.collect();
        }
    }

    private static volatile long calm=System.nanoTime();
    /** The game thread is between two frames, and holds on to nothing but what the world has. */
    public static void frame() { calm=Slices.idleSince(); }

    /** Every worker, frame and tick that is running began after this time. */
    static long quiet() {
        long at=calm,workers=Crew.oldest();
        return workers-at<0?workers:at;
    }

    // ---- The title screen.

    private static boolean fresh;
    private static final Crew.Source FILLER=(worker,band)->band==Crew.IDLE && prepare();

    private static boolean closed=true;

    /** The world has been left. */
    public static synchronized void close() {
        closed=true;
        fill();
    }

    /** Begins to {@link #prepare} if no world is open. */
    public static synchronized void fill() { if (!OFF && closed) Crew.join(FILLER); }

    /** Makes some of the arrays that a world is going to need. Returns false once there are enough. */
    private static synchronized boolean prepare() {
        if (!closed) return false;
        columns=wanted(GameSettings.RENDER_DISTANCE.value);
        boolean more=false;
        for (var shelf:shelves) {
            int want=columns*PER_COLUMN[shelf.kind],n;
            synchronized (shelf) { n=Math.min(want-shelf.free.size(),(1<<20)/SIZE[shelf.kind]); }
            if (n<=0) continue;
            more=fresh=true;
            var made=new Object[n];
            for (int i=0;i<n;i++) {
                made[i]=switch (shelf.kind) {
                    case SHORTS -> new short[4096];
                    case PAGES -> new byte[4096];
                    case BIOMES -> new byte[512];
                    default -> new double[256];
                };
                if (AUDIT) spoil(made[i]);
            }
            synchronized (shelf) { Collections.addAll(shelf.free,made); }
        }
        if (!more) Crew.leave(FILLER);
        return more;
    }

    /** A world is about to open. The arrays of the last one do not come back. */
    public static synchronized void open() {
        Crew.leave(FILLER);
        closed=false;
        for (var shelf:shelves) synchronized (shelf) { shelf.out=0; }
        // Have Java move the new ones to where they stay. It takes a tenth of a second,
        // and nobody notices behind the loading screen.
        if (fresh) System.gc();
        fresh=false;
    }

    /** The player may have changed the render distance. */
    static void expect(int distance) { columns=wanted(distance); }

    // ---- Checks.

    private static void spoil(Object array) {
        if (array instanceof short[] a) Arrays.fill(a,POISON);
        else if (array instanceof byte[] a) Arrays.fill(a,VENOM);
        else Arrays.fill((double[])array,Double.NaN);
    }
    private static void check(Object array) {
        boolean good=true;
        if (array instanceof short[] a) for (short v:a) good&=v==POISON;
        else if (array instanceof byte[] a) for (byte v:a) good&=v==VENOM;
        else for (double v:(double[])array) good&=v!=v;
        if (!good) throw new AssertionError("A column that has left memory was written to");
    }

    public static String stats() {
        var line=new StringBuilder("STOCK columns="+columns);
        String[] names={"blocks","pages","biomes","climates"};
        for (var shelf:shelves) synchronized (shelf) {
            line.append(' ').append(names[shelf.kind]).append("=free:").append(shelf.free.size()).append(",out:").append(shelf.out)
                    .append(",taken:").append(shelf.taken).append(",made:").append(shelf.made).append(",surplus:").append(shelf.surplus);
        }
        return line.toString();
    }
}
