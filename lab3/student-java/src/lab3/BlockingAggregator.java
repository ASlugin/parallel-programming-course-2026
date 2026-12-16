package lab3;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

public final class BlockingAggregator extends StudentAggregator {

    private boolean closed = false;

    private final ExecutorService workers;
    private final Map<String, Semaphore> limits;

    private final ExecutorService searches = Executors.newCachedThreadPool();

    public BlockingAggregator(Kit kit) {
        super(kit);

        int size = kit.intOption("pool", 200);
        if (size <= 0)
            throw new IllegalArgumentException("pool must be positive");
        this.workers = Executors.newFixedThreadPool(size);

        this.limits = kit.limits().entrySet().stream()
            .collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> new Semaphore(entry.getValue(), true)
            ));
    }

    @Override
    public synchronized CompletableFuture<Answer> search(Search search) {
        if (closed)
            return CompletableFuture.failedFuture(new IllegalStateException("aggregator closed"));

        SearchTask searchTask = new SearchTask(search);
        searches.execute(searchTask);
        return searchTask.answer;
    }

    private final class SearchTask implements Runnable {

        private final Search search;

        private final CompletableFuture<Answer> answer = new CompletableFuture<>();
        private final Map<PriceKey, PriceResult> prices = new ConcurrentHashMap<>();
        private final Phaser active = new Phaser(1);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private volatile boolean stopping;

        public SearchTask(Search search) {
            this.search = search;
        }

        private long remainingNanos() {
            return search.deadlineNanos() - RESERVE_NS - System.nanoTime();
        }

        @Override
        public void run() {
            try {
                try {
                    List<Callable<Void>> tasks = new ArrayList<>();
                    for (PriceKey key : priceKeys(search))
                        tasks.add(() -> {
                            price(key);
                            return null;
                        });

                    workers.invokeAll(tasks, Math.max(0, remainingNanos()), TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    synchronized (this) {
                        stopping = true;
                    }
                    active.arriveAndAwaitAdvance();
                }

                Throwable error = failure.get();
                if (error != null)
                    answer.completeExceptionally(error);
                else
                    answer.complete(answer(search, prices));
            } catch (RuntimeException | Error e) {
                answer.completeExceptionally(e);
            }
        }

        private void price(PriceKey key) {
            synchronized (this) {
                if (stopping)
                    return;
                active.register();
            }

            try {
                Semaphore permit = limits.get(key.airline());
                if (remainingNanos() <= 0 || !permit.tryAcquire(remainingNanos(), TimeUnit.NANOSECONDS))
                    return;

                try {
                    for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
                        if (stopping || remainingNanos() <= 0)
                            return;

                        PriceResult result = kit.client().get(key, search.id(), Duration.ofNanos(remainingNanos()));
                        if (result.ok()) {
                            prices.put(key, result);
                            return;
                        }
                        if (result.kind() != PriceResult.Kind.ERR || remainingNanos() < RETRY_MIN_NS)
                            return;
                    }
                } finally {
                    permit.release();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException | Error e) {
                failure.compareAndSet(null, e);
            } finally {
                active.arriveAndDeregister();
            }
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed)
                return;
            closed = true;
            searches.shutdownNow();
        }
        awaitTermination(searches);
        workers.shutdown();
        awaitTermination(workers);
    }
}
