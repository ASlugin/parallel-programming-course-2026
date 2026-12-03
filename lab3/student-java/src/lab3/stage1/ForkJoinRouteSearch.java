package lab3.stage1;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveTask;

public final class ForkJoinRouteSearch implements AutoCloseable {

    private final ScheduleIndex scheduleIndex;
    private final RouteSearch routeSearch;
    private final ForkJoinPool pool;
    private final int taskFlightThreshold;
    private List<ThreadStatistics> lastThreadStatistics = List.of();

    public ForkJoinRouteSearch(ScheduleIndex scheduleIndex, int threadCount, int threshold) {
        if (threadCount < 1)
            throw new IllegalArgumentException("thread count must be positive");
        if (threshold < 1)
            throw new IllegalArgumentException("threshold must be positive");

        this.scheduleIndex = scheduleIndex;
        this.routeSearch = new RouteSearch(scheduleIndex);
        this.taskFlightThreshold = threshold;
        this.pool = new ForkJoinPool(threadCount);
    }

    public record ThreadStatistics(
        String threadName,
        int processedFlightCount,
        long routes,
        double milliseconds
    ) {}

    public List<ThreadStatistics> threadStatistics() {
        return lastThreadStatistics;
    }

    public Result search(int from, int to, int departureDay) {
        if (departureDay < 0 || departureDay > 6)
            throw new IllegalArgumentException("day must be 0..6");

        int[] flightIds = scheduleIndex.flightsFromOnDay(from, departureDay);
        ConcurrentHashMap<String, ThreadWorkTotals> workTotalsByThread = new ConcurrentHashMap<>();
        FlightRangeTask fullRangeTask = new FlightRangeTask(from, to, flightIds, 0, flightIds.length, workTotalsByThread);
        Result searchResult = pool.invoke(fullRangeTask);

        List<ThreadStatistics> statistics = new ArrayList<>();
        for (var statisticsEntry : workTotalsByThread.entrySet()) {
            ThreadWorkTotals threadWorkTotals = statisticsEntry.getValue();
            statistics.add(new ThreadStatistics(statisticsEntry.getKey(), threadWorkTotals.flightCount,
                    threadWorkTotals.routeCount, threadWorkTotals.elapsedNanos / 1e6));
        }
        statistics.sort(Comparator.comparing(ThreadStatistics::threadName));
        lastThreadStatistics = List.copyOf(statistics);
        return searchResult;
    }

    @Override
    public void close() {
        pool.close();
    }

    private static final class ThreadWorkTotals {
        private int flightCount;
        private long routeCount;
        private long elapsedNanos;
    }

    private final class FlightRangeTask extends RecursiveTask<Result> {

        private final int originAirportId;
        private final int destinationAirportId;
        private final int[] flightIds;
        private final int startIndex;
        private final int endIndex;
        private final ConcurrentHashMap<String, ThreadWorkTotals> workTotalsByThread;

        private FlightRangeTask(int originAirportId, int destinationAirportId, int[] flightIds, int startIndex, int endIndex,
                                ConcurrentHashMap<String, ThreadWorkTotals> workTotalsByThread) {
            this.originAirportId = originAirportId;
            this.destinationAirportId = destinationAirportId;
            this.flightIds = flightIds;
            this.startIndex = startIndex;
            this.endIndex = endIndex;
            this.workTotalsByThread = workTotalsByThread;
        }

        @Override
        protected Result compute() {
            if (endIndex - startIndex <= taskFlightThreshold) {
                long taskStartNanos = System.nanoTime();
                Result taskResult = routeSearch.searchRange(originAirportId, destinationAirportId, flightIds, startIndex, endIndex);
                long taskElapsedNanos = System.nanoTime() - taskStartNanos;

                // Каждый поток обновляет только свою статистику.
                String currentThreadName = Thread.currentThread().getName();
                ThreadWorkTotals threadWorkTotals = workTotalsByThread.computeIfAbsent(currentThreadName, threadName -> new ThreadWorkTotals());
                threadWorkTotals.flightCount += endIndex - startIndex;
                threadWorkTotals.routeCount += taskResult.count();
                threadWorkTotals.elapsedNanos += taskElapsedNanos;
                return taskResult;
            }

            int middleIndex = startIndex + (endIndex - startIndex) / 2;
            FlightRangeTask leftTask = new FlightRangeTask(originAirportId, destinationAirportId, flightIds, startIndex, middleIndex, workTotalsByThread);
            FlightRangeTask rightTask = new FlightRangeTask(originAirportId, destinationAirportId, flightIds, middleIndex, endIndex, workTotalsByThread);

            leftTask.fork();
            Result rightResult = rightTask.compute();
            Result leftResult = leftTask.join();

            List<Route> topRouteCandidates = new ArrayList<>(leftResult.top());
            topRouteCandidates.addAll(rightResult.top());
            topRouteCandidates.sort(Route.ORDER);
            List<Route> topRoutes = topRouteCandidates.subList(0, Math.min(10, topRouteCandidates.size()));
            return new Result(leftResult.count() + rightResult.count(), List.copyOf(topRoutes));
        }
    }
}
