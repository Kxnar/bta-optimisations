package fixture;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.sound.SoundEngine;
import net.minecraft.client.sound.SoundEntry;
import net.minecraft.client.sound.SoundRepository;
import net.minecraft.core.sound.SoundCategory;
import paulscode.sound.Library;
import paulscode.sound.SoundBuffer;
import paulscode.sound.SoundSystem;
import paulscode.sound.SoundSystemConfig;
import paulscode.sound.Source;
import paulscode.sound.codecs.CodecJOrbis;

/** Exercise the client mixer through OpenAL Soft's null output in a disposable game. */
final class AudioCheck {
    private static void waitFor(SoundSystem system) throws Exception {
        long until = System.nanoTime() + 5_000_000_000L;
        while (true) {
            synchronized (SoundSystemConfig.THREAD_SYNC) {
                if (((List<?>) Scenario.field(system, "commandQueue")).isEmpty()) return;
            }
            if (System.nanoTime() > until) throw new AssertionError("audio queue timeout");
            Thread.sleep(1);
        }
    }

    private static void streamed(Library library, Source source) throws Exception {
        Thread worker = (Thread) Scenario.field(library, "streamThread");
        Object lock = Scenario.field(worker, "listLock");
        List<?> active = (List<?>) Scenario.field(worker, "streamingSources");
        long limit = System.nanoTime() + 15_000_000_000L;
        while (worker.isAlive()) {
            synchronized (lock) {
                // Paulscode drains its command queue before the stream thread
                // initialises the codec. Wait for the latter to finish naturally.
                if (!active.contains(source) && !source.preLoad) return;
            }
            if (System.nanoTime() > limit) throw new AssertionError("stream did not finish");
            Thread.sleep(2);
        }
        throw new AssertionError("audio worker exited");
    }

    static void verify(Minecraft minecraft) throws Exception {
        var system = SoundEngine.getSoundSystem();
        if (system == null || !"null".equals(System.getenv("ALSOFT_DRIVERS")))
            throw new AssertionError("isolated mixer required");
        waitFor(system);
        // The two long preloads exercise hundreds of page appends, including the final null page.
        var decoded = new TreeMap<String, SoundBuffer>();
        synchronized (SoundSystemConfig.THREAD_SYNC) {
            var lib = Scenario.field(system, "soundLibrary");
            var buffers = (Map<?, ?>) Scenario.field(lib, "bufferMap");
            buffers.forEach((key, value) -> {
                if (value instanceof SoundBuffer pcm && pcm.audioData != null && pcm.audioData.length >= 524288)
                    decoded.put(key.toString(), pcm);
            });
        }
        var pages = new Checks();
        int bytes = 0;
        for (var entry : decoded.entrySet()) {
            SoundBuffer sound = entry.getValue();
            pages.data.writeUTF(entry.getKey());
            pages.data.writeUTF(sound.audioFormat.toString());
            pages.data.writeInt(sound.audioData.length);
            pages.data.write(sound.audioData);
            bytes += sound.audioData.length;
        }
        if (bytes < 10_000_000) throw new AssertionError("missing long preloads " + bytes);
        pages.report("pcm-" + decoded.size() + "-" + bytes);
        var entries = new TreeMap<String, SoundEntry>();
        for (var event : SoundRepository.SOUNDS.getAllEvents())
            for (var entry : event.getEntryBag().getEntries()) {
                if (entry.type == SoundEntry.Type.FILE
                        && !entry.shouldStream
                        && entry.name.endsWith(".ogg")
                        && entry.getURL() != null
                        && ((File) Scenario.field(entry, "file")).length() < 100000) entries.put(entry.name, entry);
            }
        if (entries.size() < 4) throw new AssertionError("missing effect fixtures");
        var trace = new Checks();
        var selected = new ArrayList<>(entries.values()).subList(0, 4);
        var engine = minecraft.sndManager;
        boolean muted = (Boolean) Scenario.field(engine, "muted");
        List<String> ids = new ArrayList<>();
        try {
            engine.setMuted(false);
            for (var entry : selected) engine.preload(entry);
            waitFor(system);
            var library = (Library) Scenario.field(system, "soundLibrary");
            var buffers = (Map<?, ?>) Scenario.field(library, "bufferMap");
            var handles = (Map<?, ?>) Scenario.field(library, "ALBufferMap");
            for (var entry : selected) {
                SoundBuffer pcm;
                Object handle;
                synchronized (SoundSystemConfig.THREAD_SYNC) {
                    pcm = (SoundBuffer) buffers.get(entry.name);
                    handle = handles.get(entry.name);
                    if (pcm == null || pcm.audioData.length == 0 || handle == null)
                        throw new AssertionError("missing decoded effect");
                    trace.data.writeInt(pcm.audioData.length);
                    trace.data.write(pcm.audioData);
                }
                var codec = new CodecJOrbis();
                int at = 0;
                try {
                    if (!codec.initialize(entry.getURL())) throw new AssertionError("stream initialization");
                    for (int reads = 0; !codec.endOfStream(); reads++) {
                        if (reads > 4096) throw new AssertionError("stalled decoder");
                        SoundBuffer page = codec.read();
                        trace.data.writeInt(page == null ? -1 : page.audioData.length);
                        if (page != null) {
                            int end = at + page.audioData.length;
                            if (end > pcm.audioData.length
                                    || !Arrays.equals(page.audioData, 0, end - at, pcm.audioData, at, end))
                                throw new AssertionError("stream page disagrees with preload");
                            at = end;
                        }
                    }
                    if (at != pcm.audioData.length) throw new AssertionError("incomplete streaming audio");
                } finally {
                    codec.cleanup();
                }
                engine.preload(entry);
                String id = "fixture-buffer-" + ids.size();
                ids.add(id);
                engine.playSoundWithID(entry, SoundCategory.WORLD_SOUNDS, 0.5f, 0.875f, id);
                waitFor(system);
                synchronized (SoundSystemConfig.THREAD_SYNC) {
                    var source = library.getSource(id);
                    if (source == null
                            || source.toStream
                            || source.toLoop
                            || Scenario.field(source, "soundBuffer") != pcm
                            || handles.get(entry.name) != handle
                            || buffers.get(entry.name) != pcm) throw new AssertionError("effect buffer not reused");
                    trace.data.writeFloat(source.getPitch());
                    trace.data.writeFloat(source.sourceVolume);
                }
            }
            // Reuse a known playable file with a separate streaming key, without loading a full track.
            var base = selected.get(0);
            var stream = new SoundEntry(
                    base.parent,
                    base.pack,
                    "fixture-stream.ogg",
                    null,
                    null,
                    1,
                    1,
                    1,
                    16,
                    true,
                    false,
                    SoundEntry.Type.FILE);
            var file = SoundEntry.class.getDeclaredField("file");
            file.setAccessible(true);
            file.set(stream, file.get(base));
            Source current;
            engine.preload(stream);
            engine.playSoundWithID(stream, SoundCategory.WORLD_SOUNDS, 0.25f, 1.0f, "fixture-stream");
            waitFor(system);
            synchronized (SoundSystemConfig.THREAD_SYNC) {
                var source = current = library.getSource("fixture-stream");
                if (source == null
                        || !source.toStream
                        || source.toLoop
                        || buffers.containsKey(stream.name)
                        || handles.containsKey(stream.name)) throw new AssertionError("stream used resident buffer");
                trace.data.writeBoolean(source.toStream);
                trace.data.writeFloat(source.sourceVolume);
            }
            streamed(library, current);
            ids.add("fixture-stream");
            trace.report("mixer-5");
        } finally {
            for (String id : ids) {
                system.stop(id);
                system.removeSource(id);
            }
            waitFor(system);
            engine.setMuted(muted);
        }
    }
}
