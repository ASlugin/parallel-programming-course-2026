package lab3.stage1;

import java.util.Comparator;

public record Route(
    int price,
    int durationMinutes,
    int firstFlightId,
    int secondFlightId, // -1 if empty
    int thirdFlightId   // -1 if empty
) {

    public static final Comparator<Route> ORDER = Comparator.comparingInt(Route::price)
        .thenComparingInt(Route::durationMinutes)
        .thenComparingInt(Route::firstFlightId)
        .thenComparingInt(Route::secondFlightId)
        .thenComparingInt(Route::thirdFlightId);

    public String flightIds() {
        return firstFlightId
            + (secondFlightId < 0 ? "" : "-" + secondFlightId)
            + (thirdFlightId < 0 ? "" : "-" + thirdFlightId);
    }
}