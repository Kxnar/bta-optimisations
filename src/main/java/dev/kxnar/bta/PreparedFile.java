package dev.kxnar.bta;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.Arrays;
import java.util.zip.CRC32C;

/** Direct-mapped disk slots. Collisions are misses. No object deserialization or path keys. */
public final class PreparedFile {
    public static final class SourceKey {
        private final byte[] raw;
        private final int hash;
        public SourceKey(byte[] raw) { this.raw = raw; this.hash = Arrays.hashCode(raw); }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object o) {
            return o instanceof SourceKey k && hash == k.hash && Arrays.equals(raw, k.raw);
        }
    }
    private static final int MAGIC=0x42545001;
    private static final java.util.concurrent.atomic.AtomicInteger DIGESTS=new java.util.concurrent.atomic.AtomicInteger();
    private final byte[] key;
    private final Path directory, file;
    private final int limit;

    public PreparedFile(Path game,boolean audio,String format,byte[] source) {
        try {
            var hash=MessageDigest.getInstance("SHA-256");
            hash.update((Runtime.version()+"/"+System.getProperty("java.vendor")+"/"+format+"\0")
                    .getBytes(StandardCharsets.UTF_8));
            // Feed only the first two large inputs in slices so HotSpot also sees
            // the update loop during startup. Every source byte is hashed exactly once.
            if (source.length>16384 && DIGESTS.get()<2 && DIGESTS.incrementAndGet()<=2) {
                for (int off=0; off<source.length; off+=256)
                    hash.update(source,off,Math.min(256,source.length-off));
                key=hash.digest();
            } else {
                key=hash.digest(source);
            }
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        directory=game.resolve(".bta-optimisations");
        int slot=key[0] & (audio ? 7 : 31);
        file=directory.resolve((audio ? "pcm-" : "menu-")+slot+".bin");
        limit=audio ? 12<<20 : 2<<20;
    }

    private static int crc(byte[] bytes) {
        var crc=new CRC32C();
        crc.update(bytes,0,bytes.length);
        return (int)crc.getValue();
    }

    public byte[] read() {
        try {
            if (!Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) return null;
            try (var in=new DataInputStream(Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS))) {
                if (in.readInt()!=MAGIC || !Arrays.equals(key,in.readNBytes(key.length))) return null;
                int length=in.readInt(), checksum=in.readInt();
                if (length<=0 || length>limit) return null;
                byte[] bytes=new byte[length];
                in.readFully(bytes);
                return in.read()==-1 && crc(bytes)==checksum ? bytes : null;
            }
        } catch (IOException | SecurityException ignored) { return null; }
    }

    public byte[] keyCopy() { return key.clone(); }

    public void write(byte[] bytes) {
        if (bytes==null || bytes.length==0 || bytes.length>limit) return;
        Path temp=null;
        try {
            if (!Files.exists(directory,LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(directory);
            if (!Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(file)) return;
            temp=Files.createTempFile(directory,"prepared-",".tmp");
            try (var out=new DataOutputStream(Files.newOutputStream(temp,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS))) {
                out.writeInt(MAGIC);
                out.write(key);
                out.writeInt(bytes.length);
                out.writeInt(crc(bytes));
                out.write(bytes);
            }
            Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            temp=null;
        } catch (IOException | SecurityException ignored) {
            // Optional. Always keep the live decode on a read-only or full volume.
        } finally {
            if (temp!=null) try { Files.deleteIfExists(temp); } catch (IOException | SecurityException ignored) {}
        }
    }
}
