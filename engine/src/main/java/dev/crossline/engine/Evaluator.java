package dev.crossline.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Owns the matcher and runs it on one thread. Trades and alert changes arrive through the same queue,
 * so the matcher needs no locks and an alert takes effect at a definite point between two trades.
 *
 * <p>The queue is bounded. When it fills up, {@link #onTrade} blocks the feed rather than dropping
 * trades, because a dropped trade can be the one that crossed a threshold.
 */
public final class Evaluator implements AutoCloseable {

    /** Called on the evaluator thread for every fired or re-armed alert. May block to push back. */
    public interface TransitionHandler {
        void onTransition(Transition transition) throws InterruptedException;
    }

    /** Called on the evaluator thread after each trade has been matched. Must be quick. */
    public interface TradeObserver {
        void onEvaluated(Trade trade);
    }

    private final AlertMatcher matcher;
    private final TransitionHandler handler;
    private final TradeObserver observer;
    private final BlockingQueue<Object> inbox;
    private final Thread thread;
    private final List<Transition> reached = new ArrayList<>();
    private volatile boolean running = true;
    private volatile Throwable failure;

    private record Remove(long alertId) {}

    public Evaluator(AlertMatcher matcher, int queueCapacity, TransitionHandler handler, TradeObserver observer) {
        this.matcher = matcher;
        this.handler = handler;
        this.observer = observer;
        this.inbox = new ArrayBlockingQueue<>(queueCapacity);
        this.thread = new Thread(this::run, "evaluator");
    }

    public void start() {
        thread.start();
    }

    public void onTrade(Trade trade) throws InterruptedException {
        put(trade);
    }

    public void add(Alert alert) throws InterruptedException {
        put(alert);
    }

    public void remove(long alertId) throws InterruptedException {
        put(new Remove(alertId));
    }

    public int backlog() {
        return inbox.size();
    }

    /** False once the thread has stopped, whether it was closed or died of an error. */
    public boolean isAlive() {
        return thread.isAlive();
    }

    public Throwable failure() {
        return failure;
    }

    private void put(Object message) throws InterruptedException {
        // Waiting with a timeout means a dead evaluator cannot leave the feed thread blocked forever.
        while (!inbox.offer(message, 1, TimeUnit.SECONDS)) {
            if (!thread.isAlive()) throw new IllegalStateException("evaluator has stopped", failure);
        }
    }

    private void run() {
        List<Object> batch = new ArrayList<>(1024);
        try {
            while (running || !inbox.isEmpty()) {
                Object first = inbox.poll(100, TimeUnit.MILLISECONDS);
                if (first == null) continue;
                batch.add(first);
                inbox.drainTo(batch, 1023);
                for (Object message : batch) apply(message);
                batch.clear();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            failure = t;
            throw t;
        }
    }

    private void apply(Object message) throws InterruptedException {
        switch (message) {
            case Trade trade -> evaluate(trade);
            case Alert alert -> matcher.add(alert);
            case Remove remove -> matcher.remove(remove.alertId());
            default -> throw new IllegalArgumentException("unexpected message " + message);
        }
    }

    private void evaluate(Trade trade) throws InterruptedException {
        matcher.onTrade(trade.symbol(), trade.price(), new AlertMatcher.Listener() {
            @Override
            public void fired(Alert alert, long price) {
                reached.add(new Transition(Transition.Kind.FIRED, alert.id(), alert.firings(), price, trade, System.nanoTime()));
            }

            @Override
            public void rearmed(Alert alert, long price) {
                reached.add(new Transition(Transition.Kind.REARMED, alert.id(), alert.firings(), price, trade, System.nanoTime()));
            }
        });
        if (!reached.isEmpty()) {
            for (Transition t : reached) handler.onTransition(t);
            reached.clear();
        }
        observer.onEvaluated(trade);
    }

    /** Stops taking new work, finishes what is queued, then stops the thread. */
    @Override
    public void close() throws InterruptedException {
        running = false;
        thread.join(10_000);
        if (thread.isAlive()) thread.interrupt();
    }
}
