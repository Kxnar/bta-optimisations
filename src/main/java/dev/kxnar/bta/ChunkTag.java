package dev.kxnar.bta;

import com.mojang.nbt.tags.CompoundTag;
import java.io.*;
import java.nio.*;

/** Preflight the pinned BTA wire types before a speculative worker invokes
 * the game's NBT reader. No allocation based on an unchecked count. Unknown
 * or unusually deep sectors stay with the ordinary authoritative reader. */
final class ChunkTag {
    private final ByteBuffer input;
    private int remaining=16384;

    private ChunkTag(byte[] plain,int size) { input=ByteBuffer.wrap(plain,0,size); }

    static CompoundTag prepare(byte[] plain,int size) {
        try {
            ChunkTag scan=new ChunkTag(plain,size);
            if (scan.input.get()!=10 || !scan.string() || !scan.value(10,0) || scan.input.hasRemaining()) return null;
            return NbtScratch.read(new DataInputStream(new ByteArrayInputStream(plain,0,size)));
        } catch (IOException | RuntimeException malformed) {
            return null;
        }
    }

    private boolean skip(int count,int stride) {
        if (count<0 || count>input.remaining()/stride) return false;
        input.position(input.position()+count*stride);
        return true;
    }

    private boolean string() { return skip(input.getShort()&65535,1); }

    private boolean value(int tag,int depth) {
        if (depth>48 || --remaining<0) return false;
        return switch (tag) {
            case 1 -> skip(1,1);
            case 2 -> skip(1,2);
            case 3,5 -> skip(1,4);
            case 4,6 -> skip(1,8);
            case 7 -> skip(input.getInt(),1);
            case 8 -> string();
            case 9 -> {
                int type=input.get()&255,n=input.getInt();
                if (n<0 || n>remaining) yield false;
                for (int i=0;i<n;i++) if (!value(type,depth+1)) yield false;
                yield true;
            }
            case 10 -> {
                int type;
                while ((type=input.get()&255)!=0) if (!string() || !value(type,depth+1)) yield false;
                yield true;
            }
            case 11 -> skip(input.getInt(),2);
            case 12,13 -> skip(input.getInt(),8);
            default -> false;
        };
    }
}
