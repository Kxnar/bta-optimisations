import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import jdk.jfr.consumer.*;

/** Run as java src/test/RenderJfr.java build/mod-... after a --jit-profile diagnostic.
 * All overlaps use the wall-clock anchor in Scenario, with sub-millisecond uncertainty. */
public class RenderJfr {
    record Event(long start, long end, String type, String method, long weight, String objectClass, String thread) {}

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        String log = Files.readString(dir.resolve("game.log"));
        var begin = Pattern.compile("JIT begin=(\\S+)").matcher(log);
        if (!begin.find()) throw new IllegalArgumentException("Missing frame clock");
        Instant epoch = Instant.parse(begin.group(1));
        long[] times = Files.lines(dir.resolve("frames.txt"))
                .mapToLong(Long::parseLong)
                .toArray();
        var events = new ArrayList<Event>();
        var hot = new HashMap<String, Integer>();
        try (var file = new RecordingFile(dir.resolve("render.jfr"))) {
            while (file.hasMoreEvents()) {
                var e = file.readEvent();
                String kind = e.getEventType().getName().substring(4);
                long weight = 0;
                RecordedMethod m = null;
                String objectClass = "", thread = "";
                switch (kind) {
                    case "GCPhasePause":
                        break;
                    case "Compilation", "Deoptimization":
                        m = e.getValue("method");
                        break;
                    case "ObjectAllocationSample", "ExecutionSample":
                        if (e.getStackTrace() == null
                                || e.getStackTrace().getFrames().isEmpty()) continue;
                        m = e.getStackTrace().getFrames().get(0).getMethod();
                        if (kind.equals("ObjectAllocationSample")) {
                            weight = e.getLong("weight");
                            objectClass = e.getClass("objectClass").getName();
                            var owner = e.getThread();
                            thread = owner != null && owner.getJavaName() != null ? owner.getJavaName() : "unknown";
                        }
                        break;
                    default:
                        continue;
                }
                long start = Duration.between(epoch, e.getStartTime()).toNanos();
                String name = m == null ? "" : m.getType().getName() + "." + m.getName();
                if (kind.equals("ExecutionSample")) {
                    if (start > 0) hot.merge(name, 1, Integer::sum);
                    continue;
                }
                events.add(
                        new Event(start, start + e.getDuration().toNanos(), kind, name, weight, objectClass, thread));
            }
        }
        var warm = Pattern.compile("STABLE start=(\\d+) length=(\\d+)").matcher(log);
        var route =
                Pattern.compile("RENDER_ROUTE stationary n=(\\d+) start=(\\d+)").matcher(log);
        int split = times.length, end = times.length;
        if (warm.find()) {
            split = Integer.parseInt(warm.group(1));
            end = split + Integer.parseInt(warm.group(2));
        } else if (route.find()) {
            split = Integer.parseInt(route.group(2));
            end = split + 2 * Integer.parseInt(route.group(1));
        }
        if (split < 0 || end > times.length) throw new IllegalArgumentException("incomplete frame window");
        System.out.println("Top frame samples in the world");
        hot.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(15)
                .forEach(System.out::println);
        for (int phase = 0; phase < 2; phase++) {
            int first = phase == 0 ? 0 : split, last = phase == 0 ? split : end;
            if (first == last) continue;
            var order = new ArrayList<Integer>();
            for (int i = first; i < last; i++) order.add(i);
            order.sort(Comparator.comparingLong(i -> (i == 0 ? 0 : times[i - 1]) - times[i]));
            System.out.println(phase == 0 ? "Initial frames" : "Warmed frames");
            long from = first == 0 ? 0 : times[first - 1], to = times[last - 1];
            var deoptimized = new HashMap<String, Integer>();
            var allocated = new HashMap<String, Long>();
            var classes = new HashMap<String, Long>();
            var threads = new HashMap<String, Long>();
            int collections = 0;
            long pauses = 0, weights = 0;
            for (var e : events) {
                if (e.start >= to || e.end < from) continue;
                switch (e.type) {
                    case "GCPhasePause" -> {
                        collections++;
                        pauses += Math.min(to, e.end) - Math.max(from, e.start);
                    }
                    case "Deoptimization" -> deoptimized.merge(e.method, 1, Integer::sum);
                    case "ObjectAllocationSample" -> {
                        weights += e.weight;
                        allocated.merge(e.method, e.weight, Long::sum);
                        classes.merge(e.objectClass, e.weight, Long::sum);
                        threads.merge(e.thread, e.weight, Long::sum);
                    }
                }
            }
            System.out.printf(
                    Locale.ROOT,
                    "frames=%d GC_pauses=%d paused_ms=%.3f sampled_MB=%.2f deopts=%d%n",
                    last - first,
                    collections,
                    pauses / 1e6,
                    weights / 1e6,
                    deoptimized.values().stream().mapToInt(i -> i).sum());
            deoptimized.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .limit(5)
                    .forEach(entry -> System.out.println("deopt " + entry));
            allocated.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .limit(5)
                    .forEach(entry -> System.out.println("sampled_bytes " + entry));
            classes.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .limit(10)
                    .forEach(entry -> System.out.println("sampled_type " + entry));
            threads.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .limit(8)
                    .forEach(entry -> System.out.println("sampled_thread " + entry));
            System.out.println("sampled_pipeline_keys=" + classes.getOrDefault("dev.kxnar.bta.vulkan.PipelineKey", 0L));
            for (int i : order.subList(0, Math.min(order.size(), 12))) {
                long a = i == 0 ? 0 : times[i - 1], b = times[i];
                long pause = 0, allocation = 0, longest = 0;
                String method = "";
                int deopts = 0;
                for (Event e : events) {
                    if (e.start >= b || e.end < a) continue;
                    switch (e.type) {
                        case "GCPhasePause" -> pause += Math.min(b, e.end) - Math.max(a, e.start);
                        case "Compilation" -> {
                            if (e.end - e.start > longest) {
                                longest = e.end - e.start;
                                method = e.method;
                            }
                        }
                        case "Deoptimization" -> deopts++;
                        case "ObjectAllocationSample" -> allocation += e.weight;
                    }
                }
                System.out.printf(
                        Locale.ROOT,
                        "frame=%d ms=%.3f gc=%.3f deopts=%d sampled_MB=%.2f compile_ms=%.3f %s%n",
                        i + 1,
                        (b - a) / 1e6,
                        pause / 1e6,
                        deopts,
                        allocation / 1e6,
                        longest / 1e6,
                        method);
            }
        }
    }
}
