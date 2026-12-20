package dev.kxnar.bta;

import org.joml.FrustumIntersection;

/**
 * A two-level visibility graph in camera space. Padded parents cover several
 * nearby renderer slots or entity boxes. Only a wholly rejected parent rules
 * out a child. A collision just replaces the parent, never its identity.
 */
public final class VisibilityGraph {
    private final int[] versions=new int[1024], keys=new int[1024];
    private final boolean[] outside=new boolean[1024];
    private int version=1;

    public void reset() {
        if (++version==0) {
            java.util.Arrays.fill(versions,0);
            version=1;
        }
    }

    public boolean reject(FrustumIntersection planes,float x,float y,float z,float x1,float y1,float z1) {
        if (!(x>=-8192 && x<=x1 && x1<8192 && y>=-8192 && y<=y1 && y1<8192
                && z>=-8192 && z<=z1 && z1<8192)) return false;
        int a=((int)(x+8192))>>6,b=((int)(y+8192))>>6,c=((int)(z+8192))>>6;
        int key=a | b<<8 | c<<16;
        int index=(key*0x9e3779b9)>>>22;
        int left=(a<<6)-8192, bottom=(b<<6)-8192, back=(c<<6)-8192;
        // Addition before truncation can round a negative value up across a cell edge.
        if (x<left || y<bottom || z<back || x1>left+96 || y1>bottom+96 || z1>back+96) return false;
        if (versions[index]!=version || keys[index]!=key) {
            versions[index]=version;
            keys[index]=key;
            outside[index]=!planes.testAab(left,bottom,back,left+96,bottom+96,back+96);
        }
        return outside[index];
    }
}
