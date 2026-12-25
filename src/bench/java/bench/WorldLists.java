package bench;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.world.World;

/**
 * A world has a list of all entities and one of all block entities, and each column has its own. Checks that everything
 * in a loaded column is on the list of the world once, and belongs to that world.
 */
final class WorldLists {
    private static int missing, twice, foreign;

    private WorldLists() {}

    static void check(World world) throws ReflectiveOperationException {
        var blockEntities = countEach(world.tileEntityList);
        var entities = countEach(world.entities);
        int blockEntitiesInColumns = 0, entitiesInColumns = 0;
        for (var column : WorldInView.columns().values()) {
            for (var blockEntity : column.tileEntityMap.values()) {
                blockEntitiesInColumns++;
                look(blockEntities.getOrDefault(blockEntity, 0));
                if (blockEntity.worldObj != world || blockEntity.isInvalid()) foreign++;
            }
            for (int i = 0; i < 16; i++)
                for (var entity : column.getSection(i).entities) {
                    entitiesInColumns++;
                    look(entities.getOrDefault(entity, 0));
                    if (entity.world != world) foreign++;
                }
        }
        var ids = new HashSet<Integer>();
        int sameId = 0;
        for (var entity : world.entities) if (!ids.add(entity.id)) sameId++;
        System.out.printf(
                "BENCH lists tiles=%d/%d entities=%d/%d missing=%d twice=%d foreign=%d sameId=%d%n",
                blockEntitiesInColumns,
                world.tileEntityList.size(),
                entitiesInColumns,
                world.entities.size(),
                missing,
                twice,
                foreign,
                sameId);
    }

    private static Map<Object, Integer> countEach(List<?> list) {
        var counts = new IdentityHashMap<Object, Integer>();
        for (Object each : list) counts.merge(each, 1, Integer::sum);
        return counts;
    }

    private static void look(int timesInList) {
        if (timesInList == 0) missing++;
        if (timesInList > 1) twice++;
    }
}
