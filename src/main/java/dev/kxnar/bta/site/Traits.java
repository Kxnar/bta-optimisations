package dev.kxnar.bta.site;

import net.minecraft.core.block.*;
import net.minecraft.core.block.tag.BlockTags;
import net.minecraft.core.world.World;
import net.minecraft.core.world.pos.TilePosc;

/** Block properties that worldgen asks for once per cell, by id. Built after registration is over. */
final class Traits {
    private Traits() {}

    /** Can be swapped for another such block by writing its id. Opaque to the height map and
     * without a tile entity or a removal callback. */
    static final boolean[] PLAIN=new boolean[0x4000];
    /** Does something when placed, as gravel does. */
    static final boolean[] PLACED=new boolean[0x4000];
    static final boolean[] CARVED=new boolean[0x4000];
    static final boolean[] SURFACE=new boolean[0x4000];
    /** Has its own onChunkLoad. Everything else can skip the visit. */
    static final boolean[] REACTS=new boolean[0x4000];

    static {
        for (int id=0;id<0x4000 && id<Blocks.blocksList.length;id++) {
            Block<?> block=Blocks.blocksList[id];
            if (block==null) continue;
            CARVED[id]=Blocks.hasTag(id,BlockTags.CAVES_CUT_THROUGH);
            SURFACE[id]=Blocks.hasTag(id,BlockTags.CAVE_GEN_REPLACES_SURFACE);
            REACTS[id]=!inherits(block,"onChunkLoad",World.class,TilePosc.class);
            PLACED[id]=!inherits(block,"onPlacedByWorld",World.class,TilePosc.class);
            PLAIN[id]=id!=0 && Blocks.lightBlock[id]!=0 && !block.isEntityTile
                    && inherits(block,"onRemoved",World.class,TilePosc.class,int.class);
        }
    }

    private static boolean inherits(Block<?> block,String method,Class<?>... args) {
        try {
            return block.getClass().getMethod(method,args).getDeclaringClass()==Block.class
                    && block.getLogic().getClass().getMethod(method,args).getDeclaringClass()==BlockLogic.class;
        } catch (ReflectiveOperationException unknown) { return false; }
    }
}
