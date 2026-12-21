package dev.kxnar.bta;

/** The render loop can consume work without advancing the world clock. */
public interface FrameStream {
    // Experimental because earlier residency changes which columns simulation can see.
    boolean INSERT=Boolean.getBoolean("btaopt.frameStreaming");
    boolean BURST=!Boolean.getBoolean("btaopt.disable.burst");
    int MAX_COLUMNS=6;
    long INSERT_NS=1_500_000L, REBUILD_NS=700_000L;
    void btaopt$publish();
    boolean btaopt$full();
    boolean btaopt$emptyProbe(int x,int z);
}
