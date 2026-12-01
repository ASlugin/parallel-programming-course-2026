package lab3.stage1;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;

public final class RouteSearch {

    private final ScheduleIndex scheduleIndex;

    public RouteSearch(ScheduleIndex scheduleIndex) {
        this.scheduleIndex = scheduleIndex;
    }

    public Result search(int originAirportId, int destinationAirportId, int departureDay) {
        if (departureDay < 0 || departureDay > 6)
            throw new IllegalArgumentException("day must be 0..6");

        int[] flightIds = scheduleIndex.flightsFromOnDay(originAirportId, departureDay);
        return searchRange(originAirportId, destinationAirportId, flightIds, 0, flightIds.length);
    }

    public Result searchRange(int from, int to, int[] flightIds, int startIndex, int endIndex) {
        if (startIndex < 0 || startIndex > endIndex || endIndex > flightIds.length) {
            throw new IllegalArgumentException("invalid flight range");
        }
        TopRoutes topRoutes = new TopRoutes();
        long routeCount = 0;
        if (from == to)
            return new Result(0, List.of());

        int[] departureTimes = scheduleIndex.departureTimes;
        int[] arrivalTimes = scheduleIndex.arrivalTimes;
        int[] destinations = scheduleIndex.destinations;
        int[] prices = scheduleIndex.prices;

        for (int flightIndex = startIndex; flightIndex < endIndex; flightIndex++) {

            // Первый рейс
            int firstFlightId = flightIds[flightIndex];
            int firstDestination = destinations[firstFlightId];
            if (firstDestination == from)
                continue;

            if (firstDestination == to) {
                routeCount++;
                topRoutes.offer(
                    prices[firstFlightId],
                    arrivalTimes[firstFlightId] - departureTimes[firstFlightId],
                    firstFlightId,
                    -1,
                    -1
                );
                continue;
            }

            // Второй рейс
            int[] secondFlightIds = scheduleIndex.outgoing(firstDestination);
            int secondFlightStartIndex = scheduleIndex.firstFlightIndexInArrayAfterTime(
                secondFlightIds,
                arrivalTimes[firstFlightId] + 60
            );
            int secondFlightEndIndex = scheduleIndex.firstFlightIndexInArrayAfterTime(
                secondFlightIds,
                arrivalTimes[firstFlightId] + 361
            );
            for (int secondFlightIndex = secondFlightStartIndex; secondFlightIndex < secondFlightEndIndex; secondFlightIndex++) {
                int secondFlightId = secondFlightIds[secondFlightIndex];
                int secondDestination = destinations[secondFlightId];
                if (secondDestination == from || secondDestination == firstDestination)
                    continue;

                if (secondDestination == to) {
                    routeCount++;
                    topRoutes.offer(
                        prices[firstFlightId] + prices[secondFlightId],
                        arrivalTimes[secondFlightId] - departureTimes[firstFlightId],
                        firstFlightId,
                        secondFlightId,
                        -1
                    );
                    continue;
                }

                // Третий рейс
                int[] thirdFlightIds = scheduleIndex.flightsBetween(secondDestination, to);
                int thirdFlightStartIndex = scheduleIndex.firstFlightIndexInArrayAfterTime(
                    thirdFlightIds,
                    arrivalTimes[secondFlightId] + 60
                );
                int thirdFlightEndIndex = scheduleIndex.firstFlightIndexInArrayAfterTime(
                    thirdFlightIds,
                    arrivalTimes[secondFlightId] + 361
                );
                for (int thirdFlightIndex = thirdFlightStartIndex; thirdFlightIndex < thirdFlightEndIndex; thirdFlightIndex++) {
                    int thirdFlightId = thirdFlightIds[thirdFlightIndex];
                    routeCount++;
                    topRoutes.offer(
                        prices[firstFlightId] + prices[secondFlightId] + prices[thirdFlightId],
                        arrivalTimes[thirdFlightId] - departureTimes[firstFlightId],
                        firstFlightId,
                        secondFlightId,
                        thirdFlightId
                    );
                }
            }
        }
        return new Result(routeCount, topRoutes.getSorted());
    }

    private static final class TopRoutes {

        private final PriorityQueue<Route> bestRoutes = new PriorityQueue<>(10, Route.ORDER.reversed());

        void offer(int price, int routeDurationMinutes, int firstFlightId, int secondFlightId, int thirdFlightId) {
            Route candidate = new Route(
                price,
                routeDurationMinutes,
                firstFlightId,
                secondFlightId,
                thirdFlightId
            );
            if (bestRoutes.size() == 10) {
                Route worstRoute = bestRoutes.peek();
                if (Route.ORDER.compare(candidate, worstRoute) >= 0)
                    return;
                bestRoutes.poll();
            }
            bestRoutes.add(candidate);
        }

        List<Route> getSorted() {
            List<Route> sortedRoutes = new ArrayList<>(bestRoutes);
            sortedRoutes.sort(Route.ORDER);
            return sortedRoutes;
        }
    }
}
