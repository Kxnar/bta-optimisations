package fixture;

import com.mojang.nbt.tags.CompoundTag;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.io.DataOutputStream;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.Random;
import net.minecraft.client.Minecraft;
import net.minecraft.core.entity.Entity;
import net.minecraft.core.entity.EntityItem;
import net.minecraft.core.entity.vehicle.EntityBoat;
import net.minecraft.core.entity.vehicle.EntityMinecart;
import net.minecraft.core.item.ItemStack;
import net.minecraft.core.item.Items;
import net.minecraft.core.world.chunk.ChunkSection;
import org.joml.primitives.AABBd;

/** Only in the disposable fixture world, after the renderer samples have ended. */
final class DropTrial {
    private final Minecraft mc;
    private final ChunkSection section;
    private final ArrayList<EntityItem> drops = new ArrayList<>();
    private final IdentityHashMap<EntityItem, Integer> ids = new IdentityHashMap<>();
    private final ObjectArrayList<EntityItem> found = new ObjectArrayList<>();
    private final ObjectArrayList<Entity> mixed = new ObjectArrayList<>();
    private final AABBd box = new AABBd();
    private final MessageDigest digest;
    private final DataOutputStream data;

    private DropTrial(Minecraft minecraft, int count) throws Exception {
        this.mc = minecraft;
        section = minecraft.currentWorld.getChunkFromChunkCoords(-1, 0).getSection(9);
        if (!section.entities.isEmpty()) throw new AssertionError("occupied drop fixture");
        digest = MessageDigest.getInstance("SHA-256");
        data = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest));
        Random rng = new Random(2735);
        for (int i = 0; i < count; i++) {
            var stack = new ItemStack(Items.STICK);
            stack.stackSize = 1 + i % 12;
            var item = new EntityItem(
                    minecraft.currentWorld,
                    -15.5 + 15 * rng.nextDouble(),
                    148.25 + (i % 5) * .125,
                    .5 + 15 * rng.nextDouble(),
                    stack);
            item.xd = .018 * (i % 7 - 3);
            item.yd = 0;
            item.zd = .025 * (i % 5 - 2);
            item.age = i % 51;
            item.pickupDelay = i % 9;
            item.lifetime = i % 19 == 0 ? 5 : 12000;
            section.addEntity(item);
            drops.add(item);
            ids.put(item, i);
        }
    }

    private void close() {
        for (var e : drops) section.removeEntity(e);
        if (!section.entities.isEmpty()) throw new AssertionError("leftover drops");
    }

    private void check(double x, double y, double z, double radius) throws Exception {
        box.setMin(x - radius, y - .25, z - radius);
        box.setMax(x + radius, y + .25, z + radius);
        found.clear();
        section.getEntitiesWithin(EntityItem.class, box, found);
        int count = 0;
        for (var entity : section.entities) {
            if (entity instanceof EntityItem && entity.bb.intersectsAABB(box) && found.get(count++) != entity)
                throw new AssertionError("candidate reordering");
        }
        if (count != found.size()) throw new AssertionError("candidate count");
        data.writeInt(count);
        for (var e : found) data.writeInt(ids.get(e));
        mixed.clear();
        Entity exclude = count % 2 == 0 ? null : drops.get(count % drops.size());
        section.getEntitiesWithin(exclude, box, mixed);
        count = 0;
        for (var entity : section.entities) {
            if (entity != exclude && entity.bb.intersectsAABB(box) && mixed.get(count++) != entity)
                throw new AssertionError("mixed candidate order");
        }
        if (count != mixed.size()) throw new AssertionError("mixed candidate count");
        data.writeInt(count);
        for (var entity : mixed)
            data.writeInt(entity instanceof EntityBoat ? -2 : entity instanceof EntityMinecart ? -3 : ids.get(entity));
    }

    private void edits() throws Exception {
        var rng = new Random(0x3773);
        for (int i = 0; i < 1600; i++) {
            var e = drops.get(rng.nextInt(drops.size()));
            if (i == 450 || i == 922 || i == 1270) {
                section.removeEntity(e);
                check(e.x, e.y, e.z, 20);
                section.addEntity(e);
            }
            if (i % 13 == 0) {
                var tag = new CompoundTag();
                if (!e.save(tag)) throw new AssertionError("item NBT");
                e.setPos(48, 148, -32);
                check(48, 148, -32, .5);
                e.load(tag);
            }
            if (i % 3 == 0) e.move(.125, 0, -.25);
            else e.setPos(-16 + rng.nextInt(129) * .125, 148 + (i % 6) * .125, rng.nextInt(129) * .125);
            check(e.bb.maxX, e.y, e.z, 0);
            check(-16 + 16 * rng.nextDouble(), 148.25, 16 * rng.nextDouble(), i % 17 == 0 ? 32 : .5);
        }
    }

    private void ticks() throws Exception {
        for (int turn = 0; turn < 28; turn++) {
            int active = 0;
            for (var e : drops) {
                if (!e.isRemoved()) e.tick();
                if (turn == 15 && !e.isRemoved() && ids.get(e) % 5 == 0) e.playerTouch(mc.thePlayer);
                if (!e.isRemoved()) active++;
                data.writeInt(e.item.stackSize);
                data.writeInt(e.age);
                data.writeInt(e.pickupDelay);
                data.writeBoolean(e.isRemoved());
                data.writeDouble(e.x);
                data.writeDouble(e.y);
                data.writeDouble(e.z);
            }
            data.writeInt(active);
            var inventory = mc.thePlayer.inventory;
            int picked = 0;
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                var stack = inventory.getItem(i);
                if (stack != null && stack.itemID == Items.STICK.id) picked += stack.stackSize;
            }
            data.writeInt(picked);
            if (turn == 27) {
                if (picked <= 0 || active <= 0 || active == drops.size()) throw new AssertionError("inactive pile");
                System.out.println("AUDIT drops active=" + active + " picked=" + picked);
            }
        }
    }

    private void time() throws Exception {
        for (int pass = 0; pass < 4; pass++) {
            long hash = 7;
            long start = System.nanoTime();
            for (int i = 0; i < 65536; i++) {
                var e = drops.get(i & 511);
                if ((i & 7) == 0) e.setPos(e.x + ((i & 512) == 0 ? .125 : -.125), e.y, e.z);
                box.setMin(e.x - .625, e.y - .125, e.z - .625);
                box.setMax(e.x + .625, e.y + .125, e.z + .625);
                found.clear();
                section.getEntitiesWithin(EntityItem.class, box, found);
                hash = hash * 31 + found.size();
                for (int j = 0; j < found.size(); j++) hash = hash * 31 + ids.get(found.get(j));
            }
            long dt = System.nanoTime() - start;
            data.writeLong(hash);
            System.out.println("DROPS " + pass + " " + dt + " " + HexFormat.of().formatHex(digest.digest()));
        }
    }

    private void collisions() {
        var boats = new ArrayList<EntityBoat>();
        try {
            for (int i = 0; i < 16; i++) {
                var boat = new EntityBoat(mc.currentWorld, -15 + (i & 3) * 3, 148, 1 + (i >> 2) * 3);
                section.addEntity(boat);
                boats.add(boat);
            }
            var random = new Random(581);
            for (int i = 0; i < 512; i++) {
                var moving = boats.get(i & 15);
                if ((i & 31) == 0) {
                    section.removeEntity(moving);
                    section.addEntity(moving);
                }
                moving.setPos(-16 + random.nextDouble() * 16, 148, random.nextDouble() * 16);
                for (int pass = 0; pass < 4; pass++) {
                    double x = pass < 2 ? 32 : moving.x, z = pass < 2 ? -32 : moving.z;
                    box.setMin(x - .5, 147, z - .5);
                    box.setMax(x + .5, 149, z + .5);
                    mixed.clear();
                    section.getCollidableEntitiesWithin(box, mixed);
                    int count = 0;
                    for (Entity entity : section.collidableEntities)
                        if (entity.bb.intersectsAABB(box) && (count >= mixed.size() || mixed.get(count++) != entity))
                            throw new AssertionError("collidable order");
                    if (count != mixed.size()) throw new AssertionError("extra collidable");
                    if (pass == 0) moving.setPos(x, 148, z);
                }
            }
            System.out.println("FIXTURE verified 2048 ordered boat collision queries");
        } finally {
            for (var boat : boats) section.removeEntity(boat);
        }
    }

    static void run(Minecraft minecraft, boolean trial) throws Exception {
        var test = new DropTrial(minecraft, trial ? 512 : 321);
        try {
            if (trial) test.time();
            else {
                var boat = new EntityBoat(minecraft.currentWorld, -7.5, 148.25, 5.5);
                var cart = new EntityMinecart(minecraft.currentWorld, -4, 148.25, 7, 0);
                test.section.addEntity(boat);
                test.section.addEntity(cart);
                try {
                    test.edits();
                    boat.setPos(-10, 148.25, 8);
                    cart.setPos(-9, 148.25, 10);
                    test.check(-9, 148.25, 9, 2);
                } finally {
                    test.section.removeEntity(cart);
                    test.section.removeEntity(boat);
                }
                test.ticks();
                test.collisions();
                System.out.println("CHECK drops-321 " + HexFormat.of().formatHex(test.digest.digest()));
            }
        } finally {
            test.close();
        }
    }
}
