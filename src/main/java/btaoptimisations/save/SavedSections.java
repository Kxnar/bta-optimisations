package btaoptimisations.save;

import com.mojang.nbt.tags.CompoundTag;
import com.mojang.nbt.tags.ListTag;
import com.mojang.nbt.tags.Tag;

/** The sections of a chunk as they are in its file. */
public final class SavedSections {
    private SavedSections() {}

    /** The sections by their height, null where there is none. If a file has two of the same height, the first counts. */
    public static CompoundTag[] byHeight(ListTag sections) {
        var byHeight = new CompoundTag[16];
        for (Tag<?> tag : sections)
            if (tag instanceof CompoundTag section) {
                int y = section.getInteger("yPos");
                if (y >= 0 && y < 16 && byHeight[y] == null) byHeight[y] = section;
            }
        return byHeight;
    }
}
