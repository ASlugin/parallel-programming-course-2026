import lab3.Schedule;
import lab3.stage1.ForkJoinRouteSearch;
import lab3.stage1.Result;
import lab3.stage1.Route;
import lab3.stage1.RouteSearch;
import lab3.stage1.ScheduleIndex;
import lab3.stage1.ThreadRouteSearch;

import java.io.BufferedWriter;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.TreeSet;

public class Stage1Experiments {
    record Query(int number, String fromCode, String toCode, int from, int to, int day) {}
    record Configuration(String implementation, int threads, int threshold) {}

    private final Path dataDirectory;
    private final Path outputDirectory;
    private final int warmupRuns;
    private final int measurementRuns;
    private final int logicalCpus = Runtime.getRuntime().availableProcessors();
    private final List<Query> queries;
    private final List<Result> expectedResults;
    private final ScheduleIndex scheduleIndex;
    private final RouteSearch sequentialSearch;
    private final List<Integer> threadCounts;
    private final List<Integer> thresholds;
    private final List<Integer> measuredQueries = List.of(1, 2, 6, 11);

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        Path data = Path.of("data");
        Path output = Path.of("results/stage1/data");
        int warmup = 3;
        int runs = 5;
        for (int argument = 0; argument < args.length; argument++) {
            switch (args[argument]) {
                case "--data" -> data = Path.of(args[++argument]);
                case "--output" -> output = Path.of(args[++argument]);
                case "--warmup" -> warmup = Integer.parseInt(args[++argument]);
                case "--runs" -> runs = Integer.parseInt(args[++argument]);
                default -> throw new IllegalArgumentException("Options: --data DIR --output DIR --warmup N --runs N");
            }
        }
        if (warmup < 1 || runs < 5)
            throw new IllegalArgumentException("Need at least one warmup and five measurement runs");
        Files.createDirectories(output);
        if (Files.exists(output.resolve("runs.csv")) || Files.exists(output.resolve("environment.properties")))
            throw new IllegalArgumentException("Results already exist; choose a fresh --output directory");
        try {
            Stage1Experiments experiments = new Stage1Experiments(data, output, warmup, runs);
            experiments.run();
        } catch (Exception exception) {
            Files.writeString(output.resolve("failure.txt"), Instant.now() + "\n" + exception + "\n");
            throw exception;
        }
    }

    private Stage1Experiments(Path data, Path output, int warmup, int runs) throws Exception {
        dataDirectory = data;
        outputDirectory = output;
        warmupRuns = warmup;
        measurementRuns = runs;
        long start = System.nanoTime();
        Schedule schedule = Schedule.open(data.resolve("schedule.bin"));
        scheduleIndex = new ScheduleIndex(schedule);
        sequentialSearch = new RouteSearch(scheduleIndex);
        queries = readQueries(data.resolve("queries.txt"), schedule);
        expectedResults = readExpectedResults(data.resolve("expected-stage1.txt"));
        threadCounts = requiredThreadCounts(logicalCpus);
        int flightsInHeavyQuery = scheduleIndex.flightsFromOnDay(queries.get(5).from(), queries.get(5).day()).length;
        thresholds = requiredThresholds(flightsInHeavyQuery);
        writeEnvironment((System.nanoTime() - start) / 1e6);
        System.out.printf("P=%d; threads=%s; Q6 thresholds=%s; warmup=%d; measurements=%d%n",
                logicalCpus, threadCounts, thresholds, warmupRuns, measurementRuns);
    }

    private void run() throws Exception {
        // Official Stage1Check is run on three fresh, complete outputs.
        try (BufferedWriter correctness = Files.newBufferedWriter(outputDirectory.resolve("correctness.csv"))) {
            correctness.write("implementation,queries_matched,queries_expected,passed\n");
            verifyAllQueries(new Configuration("sequential", 1, 0), correctness);
            verifyAllQueries(new Configuration("threads", logicalCpus, 0), correctness);
            verifyAllQueries(new Configuration("forkjoin", logicalCpus, 1), correctness);
        }

        try (BufferedWriter runs = Files.newBufferedWriter(outputDirectory.resolve("runs.csv"));
             BufferedWriter workers = Files.newBufferedWriter(outputDirectory.resolve("workers.csv"))) {
            runs.write("experiment,implementation,query,threads,threshold,phase,run,milliseconds,route_count\n");
            workers.write("capture,experiment,implementation,query,threads,threshold,run,worker,first_flights,route_count,milliseconds\n");
            measureConfiguration("scaling", new Configuration("sequential", 1, 0), measuredQueries, runs, workers);
            for (int threads : threadCounts) {
                measureConfiguration("scaling", new Configuration("threads", threads, 0), measuredQueries, runs, workers);
                measureConfiguration("scaling", new Configuration("forkjoin", threads, 1), measuredQueries, runs, workers);
            }
            for (int threshold : thresholds) {
                measureConfiguration("threshold", new Configuration("forkjoin", logicalCpus, threshold), List.of(6), runs, workers);
            }
        }
        String finished = Instant.now().toString();
        Files.writeString(outputDirectory.resolve("completed.txt"), finished + "\n");
        Files.writeString(outputDirectory.resolve("environment.properties"), "finished_utc=" + finished + "\n",
                java.nio.file.StandardOpenOption.APPEND);
        System.out.println("All experiments completed: " + outputDirectory.toAbsolutePath());
    }

    private void verifyAllQueries(Configuration configuration, BufferedWriter correctness) throws Exception {
        Path answersFile = outputDirectory.resolve("correctness-" + configuration.implementation() + ".txt");
        try (ForkJoinRouteSearch forkJoin = createForkJoin(configuration);
             BufferedWriter answers = Files.newBufferedWriter(answersFile)) {
            ThreadRouteSearch threads = new ThreadRouteSearch(scheduleIndex, configuration.threads());
            for (Query query : queries) {
                long start = System.nanoTime();
                Result result = execute(configuration, query, threads, forkJoin);
                double milliseconds = (System.nanoTime() - start) / 1e6;
                checkResult(query, result);
                answers.write(String.format("Q%d %s %s %d count=%d ms=%.6f%n", query.number(),
                        query.fromCode(), query.toCode(), query.day(), result.count(), milliseconds));
                for (Route route : result.top())
                    answers.write(String.format("  %d %d %s%n", route.price(), route.durationMinutes(), route.flightIds()));
            }
        }
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Path checkLog = outputDirectory.resolve("check-" + configuration.implementation() + ".log");
        Process checker = new ProcessBuilder(java, "student-java/tools/Stage1Check.java", answersFile.toString(),
                dataDirectory.resolve("expected-stage1.txt").toString())
                .redirectErrorStream(true).redirectOutput(checkLog.toFile()).start();
        boolean passed = checker.waitFor() == 0;
        correctness.write(String.format("%s,%d,%d,%s%n", configuration.implementation(),
                passed ? queries.size() : 0, queries.size(), passed));
        correctness.flush();
        if (!passed)
            throw new IllegalStateException("Stage1Check failed: " + checkLog);
        System.out.println(configuration.implementation() + ": " + Files.readString(checkLog).trim());
    }

    private void measureConfiguration(String experiment, Configuration configuration, List<Integer> queryNumbers,
                                      BufferedWriter runs, BufferedWriter workers) throws Exception {
        System.out.printf("START %s %s threads=%d threshold=%d%n", experiment,
                configuration.implementation(), configuration.threads(), configuration.threshold());
        ThreadRouteSearch threads = new ThreadRouteSearch(scheduleIndex, configuration.threads());
        try (ForkJoinRouteSearch forkJoin = createForkJoin(configuration)) {
            for (String phase : List.of("warmup", "measurement")) {
                int repetitions = phase.equals("warmup") ? warmupRuns : measurementRuns;
                for (int repetition = 1; repetition <= repetitions; repetition++) {
                    for (int queryNumber : queryNumbers) {
                        Query query = queries.get(queryNumber - 1);
                        long start = System.nanoTime();
                        Result result = execute(configuration, query, threads, forkJoin);
                        double milliseconds = (System.nanoTime() - start) / 1e6;
                        checkResult(query, result);
                        runs.write(String.format("%s,%s,Q%d,%d,%d,%s,%d,%.6f,%d%n", experiment,
                                configuration.implementation(), queryNumber, configuration.threads(), configuration.threshold(),
                                phase, repetition, milliseconds, result.count()));
                        runs.flush();
                        if (phase.equals("measurement")) {
                            writeWorkerStatistics(workers, experiment, configuration, query, repetition, threads, forkJoin);
                        }
                    }
                    System.out.printf("  %s %d/%d done%n", phase, repetition, repetitions);
                }
            }
        }
    }

    private ForkJoinRouteSearch createForkJoin(Configuration configuration) {
        if (configuration.implementation().equals("forkjoin"))
            return new ForkJoinRouteSearch(scheduleIndex, configuration.threads(), configuration.threshold());
        return null;
    }

    private Result execute(Configuration configuration, Query query,
                           ThreadRouteSearch threads, ForkJoinRouteSearch forkJoin) throws InterruptedException {
        return switch (configuration.implementation()) {
            case "sequential" -> sequentialSearch.search(query.from(), query.to(), query.day());
            case "threads" -> threads.search(query.from(), query.to(), query.day());
            case "forkjoin" -> forkJoin.search(query.from(), query.to(), query.day());
            default -> throw new IllegalArgumentException("Unknown implementation");
        };
    }

    private void writeWorkerStatistics(BufferedWriter writer, String experiment, Configuration configuration,
                                       Query query, int repetition, ThreadRouteSearch threads,
                                       ForkJoinRouteSearch forkJoin) throws Exception {
        if (configuration.implementation().equals("threads")) {
            for (ThreadRouteSearch.ThreadStatistics worker : threads.threadStatistics()) {
                writeWorker(writer, experiment, configuration, query, repetition, Integer.toString(worker.threadNumber()),
                        worker.processedFlightCount(), worker.routes(), worker.milliseconds());
            }
        }
        if (configuration.implementation().equals("forkjoin")) {
            for (ForkJoinRouteSearch.ThreadStatistics worker : forkJoin.threadStatistics()) {
                writeWorker(writer, experiment, configuration, query, repetition, worker.threadName(),
                        worker.processedFlightCount(), worker.routes(), worker.milliseconds());
            }
        }
        writer.flush();
    }

    private void writeWorker(BufferedWriter writer, String experiment, Configuration configuration,
                             Query query, int repetition, String name, int flights, long routes, double milliseconds) throws Exception {
        writer.write(String.format("profile,%s,%s,Q%d,%d,%d,%d,%s,%d,%d,%.6f%n", experiment,
                configuration.implementation(), query.number(), configuration.threads(), configuration.threshold(),
                repetition, name, flights, routes, milliseconds));
    }

    private void checkResult(Query query, Result result) {
        if (!result.equals(expectedResults.get(query.number() - 1)))
            throw new IllegalStateException("Wrong result for Q" + query.number());
    }

    private void writeEnvironment(double preparationMilliseconds) throws Exception {
        Properties environment = new Properties();
        environment.setProperty("started_utc", Instant.now().toString());
        environment.setProperty("logical_cpus", Integer.toString(logicalCpus));
        environment.setProperty("warmup_runs", Integer.toString(warmupRuns));
        environment.setProperty("measurement_runs", Integer.toString(measurementRuns));
        environment.setProperty("thread_counts", joinNumbers(threadCounts));
        environment.setProperty("threshold_values", joinNumbers(thresholds));
        environment.setProperty("queries", "Q1,Q2,Q6,Q11");
        environment.setProperty("java_version", System.getProperty("java.version"));
        environment.setProperty("java_vm", System.getProperty("java.vm.name"));
        environment.setProperty("jvm_arguments", String.join(" ", ManagementFactory.getRuntimeMXBean().getInputArguments()));
        environment.setProperty("os_name", System.getProperty("os.name"));
        environment.setProperty("os_version", System.getProperty("os.version"));
        environment.setProperty("os_arch", System.getProperty("os.arch"));
        environment.setProperty("processor_identifier", System.getenv().getOrDefault("PROCESSOR_IDENTIFIER", "unknown"));
        environment.setProperty("max_heap_bytes", Long.toString(Runtime.getRuntime().maxMemory()));
        environment.setProperty("preparation_milliseconds", Double.toString(preparationMilliseconds));
        environment.setProperty("schedule_sha256", fileHash(dataDirectory.resolve("schedule.bin")));
        environment.setProperty("measurement_order", "sequential; increasing thread counts with threads then forkjoin; thresholds increasing; queries Q1,Q2,Q6,Q11");
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os)
            environment.setProperty("total_physical_memory_bytes", Long.toString(os.getTotalMemorySize()));
        for (int number : measuredQueries) {
            Query query = queries.get(number - 1);
            environment.setProperty("first_flights_Q" + number,
                    Integer.toString(scheduleIndex.flightsFromOnDay(query.from(), query.day()).length));
        }
        for (String file : List.of("RouteSearch", "ScheduleIndex", "Route", "Result", "ThreadRouteSearch", "ForkJoinRouteSearch")) {
            Path source = Path.of("student-java/src/lab3/stage1/" + file + ".java");
            environment.setProperty("source_sha256_" + file, fileHash(source));
        }
        try (var writer = Files.newBufferedWriter(outputDirectory.resolve("environment.properties"))) {
            environment.store(writer, "Measured environment; CPU count is what this JVM sees");
        }
    }

    private static String fileHash(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536];
            int bytes;
            while ((bytes = input.read(buffer)) != -1)
                digest.update(buffer, 0, bytes);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static List<Integer> requiredThreadCounts(int cpus) {
        TreeSet<Integer> counts = new TreeSet<>();
        for (int count = 1; count < cpus; count *= 2)
            counts.add(count);
        counts.add(cpus);
        counts.add(2 * cpus);
        return new ArrayList<>(counts);
    }

    private static List<Integer> requiredThresholds(int flights) {
        TreeSet<Integer> values = new TreeSet<>();
        int lastThreshold = Math.max(16, (flights + 1) / 2);
        for (int threshold = 1; threshold < lastThreshold; threshold *= 2)
            values.add(threshold);
        values.add(lastThreshold);
        return new ArrayList<>(values);
    }

    private static String joinNumbers(List<Integer> numbers) {
        return String.join(",", numbers.stream().map(Object::toString).toList());
    }

    private static List<Query> readQueries(Path file, Schedule schedule) throws Exception {
        List<Query> result = new ArrayList<>();
        for (String line : Files.readAllLines(file)) {
            if (line.isBlank()) continue;
            String[] fields = line.trim().split("\\s+");
            result.add(new Query(result.size() + 1, fields[0], fields[1], schedule.airportId(fields[0]),
                    schedule.airportId(fields[1]), Integer.parseInt(fields[2])));
        }
        return result;
    }

    private static List<Result> readExpectedResults(Path file) throws Exception {
        List<Result> results = new ArrayList<>();
        List<Route> routes = null;
        for (String line : Files.readAllLines(file)) {
            if (line.isBlank()) continue;
            String[] fields = line.trim().split("\\s+");
            if (line.startsWith("Q")) {
                routes = new ArrayList<>();
                results.add(new Result(Long.parseLong(fields[4].substring("count=".length())), routes));
            } else {
                String[] ids = fields[2].split("-");
                routes.add(new Route(Integer.parseInt(fields[0]), Integer.parseInt(fields[1]),
                        Integer.parseInt(ids[0]), ids.length > 1 ? Integer.parseInt(ids[1]) : -1,
                        ids.length > 2 ? Integer.parseInt(ids[2]) : -1));
            }
        }
        return results;
    }
}
