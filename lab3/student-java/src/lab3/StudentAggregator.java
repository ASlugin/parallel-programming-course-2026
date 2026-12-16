package lab3;

import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/** Your stage 2 solution. Run: ./run.sh --impl lab3.StudentAggregator --rate 100 */
public abstract class StudentAggregator implements Aggregator {

    protected final Kit kit;

    public StudentAggregator(Kit kit) {
        this.kit = kit;
    }

    protected static final long RESERVE_NS = TimeUnit.MILLISECONDS.toNanos(25);
    protected static final int MAX_ATTEMPTS = 3;
    protected static final long RETRY_MIN_NS = TimeUnit.MILLISECONDS.toNanos(20);

    static Set<PriceKey> priceKeys(Search search) {
        Set<PriceKey> keys = new LinkedHashSet<>();
        for (Search.Route route : search.routes())
            for (Flight flight : route.flights())
                keys.add(flight.priceKey());
        return keys;
    }

    static Answer answer(Search search, Map<PriceKey, PriceResult> prices) {
        List<Answer.RouteResult> routes = new ArrayList<>();
        for (Search.Route route : search.routes()) {
            boolean missing = false;
            boolean noSeats = false;
            int total = 0;
            for (Flight flight : route.flights()) {
                PriceResult result = prices.get(flight.priceKey());
                if (result == null) {
                    missing = true;
                    continue;
                }
                int price = result.priceOf(flight.id());
                if (price < 0)
                    noSeats = true;
                else
                    total += price;
            }
            routes.add(noSeats ? Answer.RouteResult.NO_SEATS
                : missing ? Answer.RouteResult.UNPRICED
                  : Answer.RouteResult.priced(total)
            );
        }
        return Answer.of(search, routes);
    }

    static void awaitTermination(ExecutorService executor) {
        boolean interrupted = false;
        while (true) {
            try {
                if (executor.awaitTermination(1, TimeUnit.SECONDS))
                    break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted)
            Thread.currentThread().interrupt();
    }
}
