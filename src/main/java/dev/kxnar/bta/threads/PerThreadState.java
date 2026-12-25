package dev.kxnar.bta.threads;

import dev.kxnar.bta.mesh.MeshScratch;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.render.LightingCache;
import net.minecraft.client.render.block.model.RenderBlocks;
import net.minecraft.core.block.BlockLogicFallingBlock;
import net.minecraft.core.block.BlockLogicLeavesBase;
import net.minecraft.core.world.chunk.Chunk;
import net.minecraft.core.world.pos.TilePos;
import org.joml.Vector2f;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * What BTA's classes use in place of their static fields. Every worker has a copy of its own, and all
 * other threads share the original. {@code StaticFieldRewriter} puts the calls into BTA's classes and
 * lists which method belongs to which field, so nothing in our own code seems to use most of these.
 */
public final class PerThreadState {
    private PerThreadState() {}

    // ---- Decoration.

    public static boolean fallInstantly() {
        Worker worker = Worker.current();
        return worker != null && worker.fallInstantly || BlockLogicFallingBlock.fallInstantly;
    }

    public static void fallInstantly(boolean value) {
        Worker worker = Worker.current();
        if (worker == null) BlockLogicFallingBlock.fallInstantly = value;
        else worker.fallInstantly = value;
    }

    public static boolean enableDecay() {
        Worker worker = Worker.current();
        return worker == null ? BlockLogicLeavesBase.enableDecay : worker.enableDecay;
    }

    public static void enableDecay(boolean value) {
        Worker worker = Worker.current();
        if (worker == null) BlockLogicLeavesBase.enableDecay = value;
        else worker.enableDecay = value;
    }

    public static Long2IntOpenHashMap ventOwners(Long2IntOpenHashMap original) {
        Worker worker = Worker.current();
        return worker == null ? original : worker.ventOwners;
    }

    private static long gameTickCounter;

    /** Numbers scheduled ticks. Only ever compared between those of one world. */
    public static long tickCounter() {
        Worker worker = Worker.current();
        return worker == null ? gameTickCounter : worker.tickCounter;
    }

    public static void tickCounter(long value) {
        Worker worker = Worker.current();
        if (worker == null) gameTickCounter = value;
        else worker.tickCounter = value;
    }

    private static int gameEntityCounter;
    /** Far above what the game thread gets to, so that no two entities have the same number. */
    private static final AtomicInteger WORKER_ENTITY_COUNTER = new AtomicInteger(1 << 30);

    public static int entityCounter() {
        return Worker.current() == null ? gameEntityCounter : WORKER_ENTITY_COUNTER.getAndIncrement();
    }

    public static void entityCounter(int value) {
        if (Worker.current() == null) gameEntityCounter = value;
    }

    // ---- Flowing water and lava. These are the scratch fields of one flow computation, under BTA's names.

    private static int gameFluidX, gameFluidZ, gameFluidMaxCount;

    public static int fluidX() {
        Worker worker = Worker.current();
        return worker == null ? gameFluidX : worker.fluidX;
    }

    public static void fluidX(int value) {
        Worker worker = Worker.current();
        if (worker == null) gameFluidX = value;
        else worker.fluidX = value;
    }

    public static int fluidZ() {
        Worker worker = Worker.current();
        return worker == null ? gameFluidZ : worker.fluidZ;
    }

    public static void fluidZ(int value) {
        Worker worker = Worker.current();
        if (worker == null) gameFluidZ = value;
        else worker.fluidZ = value;
    }

    public static int fluidMaxCount(Object logic) {
        Worker worker = Worker.current();
        return worker == null ? gameFluidMaxCount : worker.fluidMaxCount;
    }

    public static void fluidMaxCount(Object logic, int value) {
        Worker worker = Worker.current();
        if (worker == null) gameFluidMaxCount = value;
        else worker.fluidMaxCount = value;
    }

    public static int[] fluidDistances(int[] original) {
        Worker worker = Worker.current();
        return worker == null ? original : worker.fluidDistances;
    }

    public static IntArrayList fluidQueue1(IntArrayList original) {
        Worker worker = Worker.current();
        return worker == null ? original : worker.fluidQueue1;
    }

    public static IntArrayList fluidQueue2(IntArrayList original) {
        Worker worker = Worker.current();
        return worker == null ? original : worker.fluidQueue2;
    }

    // ---- Building meshes.

    public static boolean chunkIsLit() {
        return Chunk.isLit;
    }

    /** The mesh build in progress on the game thread watches this flag, so workers must not touch it. */
    public static void chunkIsLit(boolean value) {
        if (Worker.current() == null) Chunk.isLit = value;
    }

    private static MeshScratch meshScratch() {
        Worker worker = Worker.current();
        return worker == null ? null : MeshScratch.of(worker);
    }

    public static RenderBlocks renderBlocks(RenderBlocks original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.renderBlocks;
    }

    public static LightingCache lightingCache(LightingCache original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.lightingCache;
    }

    public static TilePos genericQuery(TilePos original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.genericQuery;
    }

    public static TilePos slabQuery(TilePos original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.slabQuery;
    }

    public static TilePos layerQuery(TilePos original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.layerQuery;
    }

    public static TilePos portalQuery(TilePos original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.portalQuery;
    }

    public static Vector3d vertexPosition(Vector3d original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.vertexPosition;
    }

    public static Vector3f faceVector(Vector3f original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.faceVector;
    }

    public static Vector2f vertexUv(Vector2f original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.vertexUv;
    }

    public static Vector3d fluidBr(Vector3d original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.fluidBr;
    }

    public static Vector3d fluidBl(Vector3d original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.fluidBl;
    }

    public static Vector3d fluidTr(Vector3d original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.fluidTr;
    }

    public static Vector3d fluidA(Vector3d original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.fluidA;
    }

    public static Vector3d fluidB(Vector3d original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.fluidB;
    }

    public static Vector3d fluidNormal(Vector3d original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.fluidNormal;
    }

    public static Random modelRandom(Random original) {
        MeshScratch own = meshScratch();
        return own == null ? original : own.modelRandom;
    }
}
