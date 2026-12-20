import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import jdk.jfr.consumer.*;

/** Summarize one diagnostic JVM by observed uptime. No instrumentation in the game JAR. */
public final class PhaseProfile {
    private static final Map<String,Map<String,Long>> totals=new TreeMap<>();

    private static String method(RecordedMethod m) {
        return m.getType().getName()+"."+m.getName();
    }

    private static String site(RecordedEvent event) {
        var trace=event.getStackTrace();
        if (trace!=null) for (var frame:trace.getFrames()) {
            String name=method(frame.getMethod());
            if (!name.startsWith("java.") && !name.startsWith("sun.") && !name.startsWith("jdk.")) return name;
        }
        return "(runtime)";
    }

    public static void main(String[] args) throws Exception {
        if (args.length!=2) throw new IllegalArgumentException("Pass recording.jfr and game.log");
        String log=Files.readString(Path.of(args[1]));
        var marker=Pattern.compile("FIXTURE title ms=(\\d+)").matcher(log);
        if (!marker.find()) throw new IllegalArgumentException("No title");
        long title=Long.parseLong(marker.group(1));
        var events=RecordingFile.readAllEvents(Path.of(args[0]));
        long start=events.stream().filter(e->e.getEventType().getName().equals("jdk.JVMInformation"))
                .findFirst().orElseThrow().getLong("jvmStartTime");
        System.out.println("title at "+title+" ms");
        for (var event:events) {
            long time=event.getStartTime().toEpochMilli()-start;
            String phase=time<title ? "startup" : "session";
            String type=event.getEventType().getName();
            long weight=1;
            String key;
            switch(type) {
                case "jdk.Compilation" -> {
                    key=method(event.getValue("method"));
                    weight=event.getDuration().toMillis();
                    if (weight>=250) System.out.println("compile "+time+" ms +"+weight+" ms "+key);
                }
                case "jdk.Deoptimization" -> key=method(event.getValue("method"))+" "+event.getString("reason");
                case "jdk.ObjectAllocationSample" -> {
                    key=site(event);
                    weight=event.getLong("weight")/1024;
                }
                case "jdk.GCPhasePause" -> {
                    weight=event.getDuration().toNanos()/1000;
                    key=event.getString("name");
                    if (weight>10000) System.out.println("pause "+time+" ms +"+weight+" us "+key);
                }
                case "jdk.ExecutionSample" -> key=site(event);
                default -> { continue; }
            }
            totals.computeIfAbsent(phase+" "+type,k->new HashMap<>()).merge(key,weight,Long::sum);
        }
        totals.forEach((name,methods)->{
            System.out.println(name+" total="+methods.values().stream().mapToLong(i->i).sum());
            methods.entrySet().stream().sorted(Map.Entry.<String,Long>comparingByValue().reversed())
                    .limit(8).forEach(System.out::println);
        });
    }
}
