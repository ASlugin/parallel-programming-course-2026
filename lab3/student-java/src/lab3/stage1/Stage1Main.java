package lab3.stage1;

import lab3.Schedule;

import java.nio.file.Files;
import java.nio.file.Path;

public class Stage1Main {

    private static final String DATA_DIRECTORY = "data";
    private static final String SCHEDULE_DATA = "schedule.bin";
    private static final String QUERIES_FILE = "queries.txt";

    private static final String DEFAULT_OUTPUT_FILE = "stage1-output.txt";

    public static void main(String[] args) throws Exception {
        Path data = Path.of(DATA_DIRECTORY);
        Path output = Path.of(DEFAULT_OUTPUT_FILE);

        int selectedQuery = 0;
        String implementation = "sequential";
        int threadCount = Runtime.getRuntime().availableProcessors();
        int threshold = 1;
        boolean printThreadStatistics = false;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--data" -> data = Path.of(args[++i]);
                case "--query" -> selectedQuery = Integer.parseInt(args[++i]);
                case "--output" -> output = Path.of(args[++i]);
                case "--impl" -> implementation = args[++i];
                case "--threads" -> threadCount = Integer.parseInt(args[++i]);
                case "--threshold" -> threshold = Integer.parseInt(args[++i]);
                case "--stats" -> printThreadStatistics = true;
                default -> throw new IllegalArgumentException(
                    "usage: Stage1Main [--data path] [--query 1..20] [--output file]" +
                        " [--impl sequential|threads|forkjoin] [--threads N] [--threshold N] [--stats]"
                );
            }
        }
        if (!implementation.equals("sequential") && !implementation.equals("threads") && !implementation.equals("forkjoin"))
            throw new IllegalArgumentException("implementation must be sequential, threads or forkjoin");
        if (threadCount < 1)
            throw new IllegalArgumentException("thread count must be positive");
        if (threshold < 1)
            throw new IllegalArgumentException("threshold must be positive");
        var queries = Files.readAllLines(data.resolve(QUERIES_FILE))
            .stream()
            .filter(line -> !line.isBlank())
            .toList();
        if (selectedQuery < 0 || selectedQuery > queries.size()) {
            throw new IllegalArgumentException("query number must be 1.." + queries.size());
        }

        long preparationStart = System.nanoTime();
        Schedule schedule = Schedule.open(data.resolve(SCHEDULE_DATA));
        ScheduleIndex index = new ScheduleIndex(schedule);
        RouteSearch search = new RouteSearch(index);
        ThreadRouteSearch threadSearch = new ThreadRouteSearch(index, threadCount);
        long preparationEnd = System.nanoTime();
        System.err.printf("Schedule and indexes preparation: %.1f ms%n", (preparationEnd - preparationStart) / 1e6);

        Path outputFile = output.toAbsolutePath();
        Files.createDirectories(outputFile.getParent());

        try (var forkJoinSearch = new ForkJoinRouteSearch(index, threadCount, threshold);
             var writer = Files.newBufferedWriter(outputFile)) {
            for (int i = 0; i < queries.size(); i++) {
                if (selectedQuery != 0 && selectedQuery != i + 1)
                    continue;

                String[] fields = queries.get(i).trim().split("\\s+");
                int from = schedule.airportId(fields[0]),
                    to = schedule.airportId(fields[1]);
                if (from < 0 || to < 0)
                    throw new IllegalArgumentException("unknown airport in " + queries.get(i));
                int day = Integer.parseInt(fields[2]);

                long start = System.nanoTime();
                Result result;
                if (implementation.equals("threads"))
                    result = threadSearch.search(from, to, day);
                else if (implementation.equals("forkjoin"))
                    result = forkJoinSearch.search(from, to, day);
                else
                    result = search.search(from, to, day);
                long end = System.nanoTime();

                double ms = (end - start) / 1e6;

                StringBuilder reportBuilder = new StringBuilder();
                reportBuilder.append(String.format("Q%d %s %s %d count=%d ms=%.3f%n",
                    i + 1, fields[0], fields[1], day, result.count(), ms)
                );
                for (Route route : result.top()) {
                    reportBuilder.append(String.format("  %d %d %s%n",
                        route.price(), route.durationMinutes(), route.flightIds())
                    );
                }
                String report = reportBuilder.toString();
                System.out.print(report);
                writer.write(report);
                writer.flush();
                if (printThreadStatistics && implementation.equals("threads")) {
                    for (ThreadRouteSearch.ThreadStatistics statistics : threadSearch.threadStatistics()) {
                        System.err.printf("Q%d thread=%d processedFlightCount=%d routes=%d ms=%.3f%n",
                            i + 1, statistics.threadNumber(), statistics.processedFlightCount(),
                            statistics.routes(), statistics.milliseconds());
                    }
                }
                if (printThreadStatistics && implementation.equals("forkjoin")) {
                    for (ForkJoinRouteSearch.ThreadStatistics statistics : forkJoinSearch.threadStatistics()) {
                        System.err.printf("Q%d thread=%s processedFlightCount=%d routes=%d ms=%.3f%n",
                            i + 1, statistics.threadName(), statistics.processedFlightCount(),
                            statistics.routes(), statistics.milliseconds());
                    }
                }
            }
        }
        System.err.println("Results saved to: " + outputFile);
    }
}
