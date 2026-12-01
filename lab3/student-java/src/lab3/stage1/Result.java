package lab3.stage1;

import java.util.List;

public record Result(
    long count,
    List<Route> top
) {}