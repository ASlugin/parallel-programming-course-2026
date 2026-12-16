package lab3;

import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

public final class AsyncAggregator extends StudentAggregator {

    private final ExecutorService callbacks = Executors.newFixedThreadPool(4);
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1);

    private final Map<String, AirlineState> airlineStates;
    private final Set<SearchTask> searches = ConcurrentHashMap.newKeySet();
    private boolean closed;

    public AsyncAggregator(Kit kit) {
        super(kit);
        this.airlineStates = kit.limits().entrySet().stream()
            .collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> new AirlineState(entry.getValue())
            ));
        timer.setRemoveOnCancelPolicy(true);
    }

    @Override
    public synchronized CompletableFuture<Answer> search(Search search) {
        if (closed)
            return CompletableFuture.failedFuture(new IllegalStateException("aggregator closed"));

        SearchTask searchTask = new SearchTask(search);
        searches.add(searchTask);
        callbacks.execute(searchTask);
        return searchTask.answer;
    }

    private static class AirlineState {

        private final Semaphore permits;
        private final Deque<CompletableFuture<Void>> waitingRequests = new ArrayDeque<>();

        public AirlineState(int limit) {
            permits = new Semaphore(limit);
        }

        private synchronized CompletableFuture<Void> acquire() {
            if (permits.tryAcquire())
                return CompletableFuture.completedFuture(null);

            CompletableFuture<Void> permission = new CompletableFuture<>();
            waitingRequests.addLast(permission);
            return permission;
        }

        private void release() {
            while (true) {
                CompletableFuture<Void> permission;
                synchronized (this) {
                    permission = waitingRequests.pollFirst();
                    if (permission == null) {
                        permits.release();
                        return;
                    }
                }
                if (permission.complete(null))
                    return;
            }
        }

        private void cancel(CompletableFuture<Void> permission) {
            permission.cancel(false);
            synchronized (this) {
                waitingRequests.remove(permission);
            }
        }
    }

    private class SearchTask implements Runnable {

        private final Search search;

        private final CompletableFuture<Answer> answer = new CompletableFuture<>();
        private final CompletableFuture<Void> completed = new CompletableFuture<>();
        private final Map<PriceKey, PriceResult> prices = new HashMap<>();
        private final Map<PriceCall, PriceKey> calls = new HashMap<>();
        private final Map<CompletableFuture<Void>, AirlineState> waitingRequests = new HashMap<>();
        private ScheduledFuture<?> alarm;
        private boolean finished;

        public SearchTask(Search search) {
            this.search = search;
        }

        private long remainingNanos() {
            return search.deadlineNanos() - RESERVE_NS - System.nanoTime();
        }

        @Override
        public void run() {
            List<CompletableFuture<?>> requests = new ArrayList<>();
            try {
                synchronized (this) {
                    if (!finished) {
                        alarm = timer.schedule(
                            () -> finish(null),
                            Math.max(0, remainingNanos()),
                            TimeUnit.NANOSECONDS
                        );
                        for (PriceKey key : priceKeys(search))
                            requests.add(
                                request(key, 1)
                                .whenComplete((result, error) -> {
                                    if (error != null)
                                        finish(error);
                                })
                            );
                    }
                }
            } catch (RuntimeException | Error e) {
                finish(e);
            }
            CompletableFuture.allOf(requests.toArray(CompletableFuture[]::new))
                .whenComplete((result, error) -> {
                    finish(error);
                    searches.remove(this);
                    completed.complete(null);
                });
        }

        private CompletableFuture<PriceResult> request(PriceKey key, int attempt) {
            AirlineState airlineState = airlineStates.get(key.airline());
            CompletableFuture<Void> permission;
            synchronized (this) {
                if (finished || remainingNanos() <= 0)
                    return CompletableFuture.completedFuture(PriceResult.TIMEOUT);

                permission = airlineState.acquire();
                waitingRequests.put(permission, airlineState);
            }


            return permission.thenComposeAsync(ignored -> startCall(key, permission), callbacks)
                .handle((result, error) -> {

                    if (!permission.isCompletedExceptionally())
                        airlineState.release();
                    if (error != null) {
                        Throwable cause = causeOf(error);
                        if (cause instanceof CancellationException)
                            return PriceResult.TIMEOUT;
                        throw new CompletionException(cause);
                    }
                    return result;
                })
                .thenCompose(result -> {
                    if (result.kind() == PriceResult.Kind.ERR
                        && attempt < MAX_ATTEMPTS
                        && remainingNanos() >= RETRY_MIN_NS
                    ) {
                        return request(key, attempt + 1);
                    }
                    return CompletableFuture.completedFuture(result);
                });
        }

        private synchronized CompletableFuture<PriceResult> startCall(PriceKey key, CompletableFuture<Void> permission) {
            waitingRequests.remove(permission);
            if (finished || remainingNanos() <= 0)
                return CompletableFuture.completedFuture(PriceResult.TIMEOUT);

            PriceCall call = kit.client().getAsync(key, search.id());
            calls.put(call, key);
            return call.future().whenCompleteAsync((result, error) -> {
                synchronized (this) {
                    calls.remove(call);
                    if (!finished && result != null && result.ok())
                        prices.put(key, result);
                }
            }, callbacks);
        }

        private void finish(Throwable error) {
            Throwable failure = causeOf(error);
            Map<PriceKey, PriceResult> results;
            synchronized (this) {
                if (finished)
                    return;

                finished = true;
                if (alarm != null)
                    alarm.cancel(false);

                waitingRequests.forEach((permission, airlineState) ->
                    airlineState.cancel(permission)
                );
                waitingRequests.clear();

                for (Map.Entry<PriceCall, PriceKey> entry : calls.entrySet()) {
                    PriceCall call = entry.getKey();
                    try {
                        call.cancel();
                        if (!call.future().isCompletedExceptionally()) {
                            PriceResult result = call.future().getNow(null);
                            if (result != null && result.ok())
                                prices.put(entry.getValue(), result);
                        }
                    } catch (RuntimeException | Error e) {
                        call.future().completeExceptionally(e);
                        if (failure == null)
                            failure = e;
                    }
                }
                calls.clear();
                results = new HashMap<>(prices);
            }
            if (failure != null) {
                answer.completeExceptionally(failure);
            } else {
                try {
                    answer.complete(answer(search, results));
                } catch (RuntimeException | Error e) {
                    answer.completeExceptionally(e);
                }
            }
        }
    }

    private static Throwable causeOf(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null)
            error = error.getCause();
        return error;
    }

    @Override
    public void close() {
        List<SearchTask> pending;
        synchronized (this) {
            if (closed)
                return;
            closed = true;
            pending = List.copyOf(searches);
        }
        pending.forEach(searchTask -> searchTask.finish(null));
        CompletableFuture.allOf(pending.stream()
            .map(searchTask -> searchTask.completed)
            .toArray(CompletableFuture[]::new)
        ).join();
        timer.shutdownNow();
        callbacks.shutdown();
        awaitTermination(timer);
        awaitTermination(callbacks);
    }
}
