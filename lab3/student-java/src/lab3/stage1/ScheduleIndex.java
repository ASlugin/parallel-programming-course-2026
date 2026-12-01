package lab3.stage1;

import lab3.Schedule;

import java.util.Arrays;

public final class ScheduleIndex {

    // Кол-во аэропортов
    private final int airports;
    // Кол-во рейсов
    private final int flights;

    // Список рейсов из аэропортов
    // flightByOrigin[from] - все рейсы из аэропорта from, отсортированные по времени вылета.
    private final int[][] flightsByOrigin;

    // группировка рейсов по направлениям from -> to
    // flightsByDirection[from * airports + to] - все рейсы из from в to
    private final int[][] flightsByDirection;

    public final int[] departureTimes;
    public final int[] arrivalTimes;
    public final int[] destinations;
    public final int[] prices;

    public ScheduleIndex(Schedule schedule) {
        this.airports = schedule.nAirports;
        this.flights = schedule.nFlights;
        this.departureTimes = new int[flights];
        this.arrivalTimes = new int[flights];
        this.destinations = new int[flights];
        this.prices = new int[flights];
        this.flightsByOrigin = new int[airports][];
        this.flightsByDirection = new int[airports * airports][];
        init(schedule);
    }

    /**
     * Рейсы из from в день day, отсортированные по времени вылета
     */
    public int[] flightsFromOnDay(int from, int day) {
        int[] ids = flightsByOrigin[from];
        return Arrays.copyOfRange(ids,
            firstFlightIndexInArrayAfterTime(ids, day * 1440),
            firstFlightIndexInArrayAfterTime(ids, (day + 1) * 1440)
        );
    }

    /**
     * Все рейсы из аэропорта from
     */
    public int[] outgoing(int from) {
        return flightsByOrigin[from];
    }

    /**
     * Все рейсы из from в to
     */
    public int[] flightsBetween(int from, int to) {
        return flightsByDirection[from * airports + to];
    }

    /**
     * Поиск индекса первого рейса, которые вылетает после указанного времени включительно
     */
    public int firstFlightIndexInArrayAfterTime(int[] flightIds, int time) {
        int left = 0, right = flightIds.length;
        while (left < right) {
            int mid = left + (right - left) / 2;
            if (departureTimes[flightIds[mid]] < time) {
                left = mid + 1;
            } else {
                right = mid;
            }
        }
        return left;
    }

    private void init(Schedule schedule) {

        int[] originCounts = new int[airports];
        int[] directionCounts = new int[airports * airports];
        for (int flightId = 0; flightId < flights; flightId++) {
            int from = schedule.from(flightId);
            int to = schedule.to(flightId);
            departureTimes[flightId] = schedule.dep(flightId);
            arrivalTimes[flightId] = schedule.arr(flightId);
            destinations[flightId] = to;
            prices[flightId] = schedule.price(flightId);
            originCounts[from]++;
            directionCounts[from * airports + to]++;
        }

        Integer[][] sortedFlightsByOrigin = new Integer[airports][];
        for (int from = 0; from < airports; from++)
            sortedFlightsByOrigin[from] = new Integer[originCounts[from]];

        int[] positions = new int[airports];
        for (int flightId = 0; flightId < flights; flightId++) {
            int from = schedule.from(flightId);

            int position = positions[from];
            sortedFlightsByOrigin[from][position] = flightId;
            positions[from] = position + 1;
        }

        for (int pair = 0; pair < flightsByDirection.length; pair++) {
            flightsByDirection[pair] = new int[directionCounts[pair]];
        }
        Arrays.fill(directionCounts, 0);
        for (int from = 0; from < airports; from++) {
            Arrays.sort(sortedFlightsByOrigin[from],
                (firstFlightId, secondFlightId) -> {
                    int timeComparison = Integer.compare(departureTimes[firstFlightId], departureTimes[secondFlightId]);
                    if (timeComparison != 0)
                        return timeComparison;
                    return Integer.compare(firstFlightId, secondFlightId);
                });

            int[] outgoing = new int[sortedFlightsByOrigin[from].length];
            for (int i = 0; i < outgoing.length; i++) {
                int id = sortedFlightsByOrigin[from][i];
                outgoing[i] = id;

                int pair = from * airports + destinations[id];
                flightsByDirection[pair][directionCounts[pair]] = id;
                directionCounts[pair]++;
            }
            flightsByOrigin[from] = outgoing;
            sortedFlightsByOrigin[from] = null;
        }
    }
}
