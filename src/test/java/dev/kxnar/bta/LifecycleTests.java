package dev.kxnar.bta;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class LifecycleTests {
    static void run() throws Exception {
        var dir=Files.createTempDirectory("prepared-file-");
        try {
            byte[] raw={1,2,3}, result={4,5,6};
            var cache=new PreparedFile(dir,false,"trial",raw);
            assert cache.read()==null;
            cache.write(result);
            assert Arrays.equals(result,cache.read());
            assert new PreparedFile(dir,false,"changed",raw).read()==null;
            assert new PreparedFile(dir,false,"trial",new byte[]{3,2,1}).read()==null;
            var folder=dir.resolve(".bta-optimisations");
            Path target;
            try (var files=Files.list(folder)) { target=files.findFirst().orElseThrow(); }
            byte[] bytes=Files.readAllBytes(target);
            for (int i:new int[]{0,4,36,40,44}) {
                bytes[i]^=1;
                Files.write(target,bytes);
                assert cache.read()==null;
                bytes[i]^=1;
            }
            Files.write(target,Arrays.copyOf(bytes,bytes.length-1));
            assert cache.read()==null;
            Files.write(target,Arrays.copyOf(bytes,bytes.length+1));
            assert cache.read()==null;
            cache.write(result);
            cache.write(new byte[(2<<20)+1]);
            assert Arrays.equals(result,cache.read());
            Files.move(target,dir.resolve("original"));
            Files.createSymbolicLink(target,dir.resolve("original"));
            cache.write(new byte[]{99});
            assert cache.read()==null && Files.isSymbolicLink(target);
        } finally {
            try (var files=Files.walk(dir)) {
                for (var file:files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
        var fence=new WriteFence();
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var values=new ArrayList<Integer>();
        fence.submit(()->{ entered.countDown(); release.await(); });
        assert entered.await(5,TimeUnit.SECONDS);
        for (int i=0;i<63;i++) {
            int value=i;
            fence.submit(()->values.add(value));
        }
        var interrupted=new AtomicBoolean();
        var opener=new Thread(()->{
            Thread.currentThread().interrupt();
            fence.await();
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        opener.start();
        opener.join(30);
        assert opener.isAlive() && fence.busy() && values.isEmpty();
        release.countDown();
        opener.join(5000);
        assert !opener.isAlive() && interrupted.get() && !fence.busy();
        assert values.equals(java.util.stream.IntStream.range(0,63).boxed().toList());
        var failure=new IOException("injected write failure");
        fence.submit(()->{ throw failure; });
        for (int i=0;i<2;i++) {
            try { fence.await(); throw new AssertionError("lost write error"); }
            catch (IllegalStateException expected) { assert expected.getCause()==failure; }
        }
        System.out.println("Prepared file integrity, FIFO, interrupted wait and latched failure passed");
    }
}
