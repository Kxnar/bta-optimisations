package dev.kxnar.bta;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.*;
import net.minecraft.core.world.pos.ChunkPos;

final class RegionForecastTests {
    private static byte[] encoded(byte[] input) throws IOException {
        var body = new ByteArrayOutputStream();
        try (var stream = new DeflaterOutputStream(body)) { stream.write(input); }
        return body.toByteArray();
    }

    private static RegionInput.Source open(byte[] compressed) {
        return new RegionInput.Source(new RegionInput(new ByteArrayInputStream(compressed)));
    }

    private static void write(Path file, byte[] data) throws IOException {
        var bytes = ByteBuffer.allocate(3*4096);
        bytes.putInt(1023*4,2*256+1);
        bytes.position(8192);
        bytes.putInt(data.length+1).put((byte)2).put(data);
        Files.write(file,bytes.array());
    }

    private static void prime(RegionReadAhead window, File root, byte[] input) throws Exception {
        try (var previous = open(input)) {
            window.advance(root,-2,-1,previous,new ChunkPos(-1,-1));
        }
    }

    private static void expect(RegionReadAhead window, File root, int x, byte[] compressed, byte[] plain,
                               boolean prepared) throws Exception {
        try (var actual = open(compressed)) {
            window.advance(root,x,-1,actual,null);
            assert actual.prepared() == prepared;
            assert Arrays.equals(plain,actual.chunk().readAllBytes());
        }
    }

    private static void decoded() throws Exception {
        var root=new com.mojang.nbt.tags.CompoundTag();
        var level=new com.mojang.nbt.tags.CompoundTag();
        level.putInt("xPos",-13);
        level.putInt("zPos",42);
        level.put("blocks",new com.mojang.nbt.tags.ShortArrayTag(new short[4096]));
        level.put("temp",new com.mojang.nbt.tags.DoubleArrayTag(new double[256]));
        root.put("Level",level);
        var out=new ByteArrayOutputStream();
        com.mojang.nbt.NbtIo.write(root,new DataOutputStream(out));
        byte[] raw=out.toByteArray(), compressed=encoded(raw);
        var scratch=new RegionReadAhead.Page();
        scratch.length=compressed.length;
        scratch.size=raw.length;
        System.arraycopy(compressed,0,scratch.encoded,0,compressed.length);
        System.arraycopy(raw,0,scratch.plain,0,raw.length);
        var page=new RegionReadAhead.Page(scratch);
        assert page.decoded!=null && page.encoded.length==compressed.length;
        Arrays.fill(scratch.plain,(byte)-1);
        Arrays.fill(scratch.encoded,(byte)0);
        try (var stale=open(encoded(new byte[400]))) { assert !stale.accept(page); }
        try (var current=open(compressed)) {
            assert current.accept(page);
            assert current.readTag().getCompound("Level").getInteger("xPos")==-13;
            assert page.decoded==null;
        }
        for (int i=0;i<raw.length;i+=127) assert ChunkTag.prepare(raw,i)==null;
        for (int type:new int[]{7,11,12,13,127}) {
            byte[] invalid={10,0,0,(byte)type,0,0,127,-1,-1,-1,0};
            assert ChunkTag.prepare(invalid,invalid.length)==null;
        }
        byte[] nested=new byte[256];
        for (int i=0;i<60;i++) nested[3*i]=10;
        assert ChunkTag.prepare(nested,nested.length)==null;
    }

    static void run() throws Exception {
        decoded();
        var path = Files.createTempDirectory("saved-sector");
        try {
            var root = path.toFile();
            var file = Files.createDirectory(path.resolve("region")).resolve("r.-1.-1.mcr");
            var window = new RegionReadAhead(Runnable::run);
            byte[] first = new byte[143360], second = new byte[first.length];
            Arrays.fill(first,(byte)21);
            Arrays.fill(second,(byte)45);
            var a = encoded(first);
            var b = encoded(second);
            assert a.length == b.length;
            write(file,a);
            prime(window,root,a);
            expect(window,root,-1,a,first,true);
            prime(window,root,a);
            write(file,b);
            expect(window,root,-1,b,second,false);
            prime(window,root,b);
            expect(window,root,-2,b,second,false);
            prime(window,root,b);
            expect(window,new File(root,"other"),-1,b,second,false);
            prime(window,root,b);
            window.idle();
            expect(window,root,-1,b,second,false);
            // A nested load may not overwrite a view still owned by the outer NBT read.
            prime(window,root,b);
            try (var outer = open(b)) {
                write(file,a);
                window.advance(root,-1,-1,outer,new ChunkPos(-1,-1));
                assert outer.prepared();
                expect(window,root,-1,a,first,true);
                assert Arrays.equals(outer.chunk().readAllBytes(),second);
            }
            for (var bad : List.of(new byte[0],new byte[25],encoded(new byte[262145]))) {
                write(file,bad);
                prime(window,root,a);
                expect(window,root,-1,a,first,false);
            }
            Files.write(file,new byte[100]);
            prime(window,root,a);
            expect(window,root,-1,a,first,false);
            var denied = new RegionReadAhead(job -> { throw new RejectedExecutionException(); });
            prime(denied,root,a);
            expect(denied,root,-1,a,first,false);
            var queue = new ArrayList<Runnable>();
            var controlled = new RegionReadAhead(queue::add);
            prime(controlled,root,a);
            prime(controlled,root,a);
            assert queue.size() == 1;
            var closing = CompletableFuture.runAsync(controlled::close);
            queue.get(0).run();
            closing.get(2,TimeUnit.SECONDS);
            prime(controlled,root,a);
            assert queue.size() == 1;
            window.close();
            System.out.println("Bounded region reads, same-length replacement, nested ownership and close passed");
        } finally {
            try (var paths=Files.walk(path)) {
                for (var p : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }
}
