package lab3.stage1;

import java.util.ArrayList;
import java.util.List;

public final class ThreadRouteSearch {

    private final ScheduleIndex scheduleIndex;
    private final RouteSearch routeSearch;
    private final int threadCount;
    private List<ThreadStatistics> lastThreadStatistics = List.of();

    public ThreadRouteSearch(ScheduleIndex scheduleIndex, int threadCount) {
        if (threadCount < 1)
            throw new IllegalArgumentException("thread count must be positive");

        this.scheduleIndex = scheduleIndex;
        this.routeSearch = new RouteSearch(scheduleIndex);
        this.threadCount = threadCount;
    }

    public record ThreadStatistics(
        int threadNumber,
        int processedFlightCount,
        long routes,
        double milliseconds
    ) {}

    public List<ThreadStatistics> threadStatistics() {
        return lastThreadStatistics;
    }

    public Result search(int from, int to, int departureDay) throws InterruptedException {
        if (departureDay < 0 || departureDay > 6)
            throw new IllegalArgumentException("day must be 0..6");

        int[] flightIds = scheduleIndex.flightsFromOnDay(from, departureDay);
        SearchThread[] searchThreads = new SearchThread[threadCount];

        int flightsPerThread = flightIds.length / threadCount;
        int extraFlights = flightIds.length % threadCount;
        int startIndex = 0;

        for (int threadIndex = 0; threadIndex < threadCount; threadIndex++) {
            int assignedFlightCount = flightsPerThread;
            if (threadIndex < extraFlights)
                assignedFlightCount++;

            int endIndex = startIndex + assignedFlightCount;
            searchThreads[threadIndex] = new SearchThread(threadIndex + 1, from, to, flightIds, startIndex, endIndex);
            startIndex = endIndex;
        }

        for (SearchThread searchThread : searchThreads)
            searchThread.start();
        for (SearchThread searchThread : searchThreads)
            searchThread.join();


        long routeCount = 0;
        List<Route> topRouteCandidates = new ArrayList<>();
        List<ThreadStatistics> statistics = new ArrayList<>();
        for (SearchThread searchThread : searchThreads) {
            if (searchThread.failure != null)
                throw searchThread.failure;

            routeCount += searchThread.searchResult.count();
            topRouteCandidates.addAll(searchThread.searchResult.top());
            statistics.add(
                new ThreadStatistics(
                    searchThread.threadNumber,
                    searchThread.endIndex - searchThread.startIndex,
                    searchThread.searchResult.count(),
                    searchThread.elapsedNanos / 1e6
                )
            );
        }
        lastThreadStatistics = List.copyOf(statistics);

        topRouteCandidates.sort(Route.ORDER);
        List<Route> topRoutes = topRouteCandidates.subList(0, Math.min(10, topRouteCandidates.size()));
        return new Result(routeCount, topRoutes);
    }

    private final class SearchThread extends Thread {

        private final int threadNumber;
        private final int originAirportId;
        private final int destinationAirportId;
        private final int[] flightIds;
        private final int startIndex;
        private final int endIndex;
        private Result searchResult;
        private RuntimeException failure;
        private long elapsedNanos;

        private SearchThread(int threadNumber, int originAirportId, int destinationAirportId, int[] flightIds, int startIndex, int endIndex) {
            super("stage1-worker-" + threadNumber);
            this.threadNumber = threadNumber;
            this.originAirportId = originAirportId;
            this.destinationAirportId = destinationAirportId;
            this.flightIds = flightIds;
            this.startIndex = startIndex;
            this.endIndex = endIndex;
        }

        @Override
        public void run() {
            long startNanos = System.nanoTime();
            try {
                searchResult = routeSearch.searchRange(originAirportId, destinationAirportId, flightIds, startIndex, endIndex);
            } catch (RuntimeException exception) {
                failure = exception;
            } finally {
                elapsedNanos = System.nanoTime() - startNanos;
            }
        }
    }
}
