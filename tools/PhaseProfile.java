import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import jdk.jfr.consumer.*;

/** Summarize one diagnostic JVM by observed uptime. No instrumentation in the game JAR. */
public final class PhaseProfile {
    private static final Map<String, Map<String, Long>> totals = new TreeMap<>();

    private static String method(RecordedMethod m) {
        return m.getType().getName() + "." + m.getName();
    }

    private static String site(RecordedEvent event) {
        var trace = event.getStackTrace();
        if (trace != null)
            for (var frame : trace.getFrames()) {
                String name = method(frame.getMethod());
                if (!name.startsWith("java.") && !name.startsWith("sun.") && !name.startsWith("jdk.")) return name;
            }
        return "(runtime)";
    }

    private static boolean preview(RecordedEvent event) {
        var stack = event.getStackTrace();
        if (stack == null) return false;
        for (var frame : stack.getFrames())
            if (frame.getMethod().getType().getName().equals("net.minecraft.client.world.WorldEmpty")) return true;
        return false;
    }

    private static void interval(String label, long from, long to, long start, List<RecordedEvent> events) {
        if (to <= from) return;
        long samples = 0, viewer = 0, viewerBytes = 0, alloc = 0, traps = 0, paused = 0, compile = 0;
        for (var e : events) {
            long t = e.getStartTime().toEpochMilli() - start;
            // Sum only the part of an invocation that overlaps the requested interval.
            long overlap = Math.min(to, e.getEndTime().toEpochMilli() - start) - Math.max(from, t);
            if (overlap > 0 && e.getEventType().getName().equals("jdk.Compilation")) compile += overlap;
            if (t < from || t >= to) continue;
            switch (e.getEventType().getName()) {
                case "jdk.ExecutionSample" -> {
                    samples++;
                    if (preview(e)) viewer++;
                }
                case "jdk.ObjectAllocationSample" -> {
                    long bytes = e.getLong("weight");
                    alloc += bytes;
                    if (preview(e)) viewerBytes += bytes;
                }
                case "jdk.Deoptimization" -> traps++;
                case "jdk.GCPhasePause" -> paused += e.getDuration().toNanos() / 1000;
            }
        }
        System.out.printf(
                "%s [%d,%d) ms samples=%d viewer=%d allocation_KiB=%d viewer_KiB=%d traps=%d pause_us=%d"
                        + " compile_ms=%d%n",
                label, from, to, samples, viewer, alloc / 1024, viewerBytes / 1024, traps, paused, compile);
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 3)
            throw new IllegalArgumentException("Pass recording.jfr game.log [frames.txt]");
        String log = Files.readString(Path.of(args[1]));
        var marker = Pattern.compile("FIXTURE title ms=(\\d+)").matcher(log);
        if (!marker.find()) throw new IllegalArgumentException("No title");
        long title = Long.parseLong(marker.group(1));
        var events = RecordingFile.readAllEvents(Path.of(args[0]));
        long start = events.stream()
                .filter(e -> e.getEventType().getName().equals("jdk.JVMInformation"))
                .findFirst()
                .orElseThrow()
                .getLong("jvmStartTime");
        System.out.println("title at " + title + " ms");
        var life = Pattern.compile("LIFE first_ns=(\\d+) near_ns=\\d+ settle_ns=(\\d+)")
                .matcher(log);
        if (life.find()) {
            // Approximate to the title uptime sample. Fixture setup and logging add some skew.
            interval("entry", title, title + Long.parseLong(life.group(1)) / 1_000_000, start, events);
            if (args.length == 3) {
                var frames = Files.readAllLines(Path.of(args[2])).stream()
                        .mapToLong(Long::parseLong)
                        .toArray();
                if (frames.length < 180) throw new IllegalArgumentException("Missing final drain");
                long anchor = title + (Long.parseLong(life.group(2)) - frames[frames.length - 1]) / 1_000_000;
                var stable =
                        Pattern.compile("STABLE start=(\\d+) length=(\\d+)").matcher(log);
                if (stable.find()) {
                    int first = Integer.parseInt(stable.group(1)) - 1;
                    int quarter = Integer.parseInt(stable.group(2)) / 4;
                    for (int q = 0; q < 4; q++)
                        interval(
                                "replay " + q,
                                anchor + frames[first + q * quarter] / 1_000_000,
                                anchor + frames[first + (q + 1) * quarter] / 1_000_000,
                                start,
                                events);
                }
                interval(
                        "last 180",
                        anchor + frames[frames.length - 180] / 1_000_000,
                        anchor + frames[frames.length - 1] / 1_000_000,
                        start,
                        events);
            }
        }
        for (var event : events) {
            long time = event.getStartTime().toEpochMilli() - start;
            String phase = time < title ? "startup" : "session";
            String type = event.getEventType().getName();
            long weight = 1;
            String key;
            switch (type) {
                case "jdk.Compilation" -> {
                    key = method(event.getValue("method"));
                    weight = event.getDuration().toMillis();
                    if (weight >= 250) System.out.println("compile " + time + " ms +" + weight + " ms " + key);
                }
                case "jdk.Deoptimization" -> key = method(event.getValue("method")) + " " + event.getString("reason");
                case "jdk.ObjectAllocationSample" -> {
                    key = site(event);
                    weight = event.getLong("weight") / 1024;
                }
                case "jdk.GCPhasePause" -> {
                    weight = event.getDuration().toNanos() / 1000;
                    key = event.getString("name");
                    if (weight > 10000) System.out.println("pause " + time + " ms +" + weight + " us " + key);
                }
                case "jdk.ExecutionSample" -> key = site(event);
                default -> {
                    continue;
                }
            }
            totals.computeIfAbsent(phase + " " + type, k -> new HashMap<>()).merge(key, weight, Long::sum);
        }
        totals.forEach((name, methods) -> {
            System.out.println(name + " total="
                    + methods.values().stream().mapToLong(i -> i).sum());
            methods.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .limit(8)
                    .forEach(System.out::println);
        });
    }
}
