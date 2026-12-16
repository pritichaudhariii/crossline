package dev.crossline.evaluation;

import dev.crossline.engine.Transition;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Takes transitions off the evaluator thread and saves them in batches, so a slow commit delays other
 * alerts and not the matching of trades. While the database is away it keeps the batch and retries;
 * once its queue is full the evaluator, and then the feed, waits.
 */
public final class TransitionWriter implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(TransitionWriter.class);
    private static final int MAX_BATCH = 500;

    public interface SavedListener {
        void saved(List<Transition> batch, long savedNanos);
    }

    private final TransitionStore store;
    private final SavedListener listener;
    private final BlockingQueue<Transition> queue = new ArrayBlockingQueue<>(20_000);
    private final Thread thread = new Thread(this::run, "transition-writer");
    private volatile boolean running = true;
    private volatile String problem;

    public TransitionWriter(TransitionStore store, SavedListener listener) {
        this.store = store;
        this.listener = listener;
    }

    public void start() {
        thread.start();
    }

    public void submit(Transition transition) throws InterruptedException {
        queue.put(transition);
    }

    public int backlog() {
        return queue.size();
    }

    /** What is stopping writes right now, or null. */
    public String problem() {
        return thread.isAlive() ? problem : "writer has stopped";
    }

    private void run() {
        List<Transition> batch = new ArrayList<>(MAX_BATCH);
        try {
            while (running || !queue.isEmpty()) {
                Transition first = queue.poll(100, TimeUnit.MILLISECONDS);
                if (first == null) continue;
                batch.add(first);
                queue.drainTo(batch, MAX_BATCH - 1);
                saveWithRetry(batch);
                batch = new ArrayList<>(MAX_BATCH);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void saveWithRetry(List<Transition> batch) throws InterruptedException {
        long pauseMillis = 50;
        while (true) {
            try {
                store.save(batch);
                problem = null;
                listener.saved(batch, System.nanoTime());
                return;
            } catch (SQLException e) {
                problem = e.getMessage();
                log.error("Cannot save {} alert changes, trying again in {} ms", batch.size(), pauseMillis, e);
                TimeUnit.MILLISECONDS.sleep(pauseMillis);
                pauseMillis = Math.min(pauseMillis * 2, 5_000);
            }
        }
    }

    /** Saves what is queued, then stops. */
    @Override
    public void close() throws InterruptedException {
        running = false;
        thread.join(10_000);
        if (thread.isAlive()) {
            log.error("Stopping with {} alert changes unsaved", queue.size());
            thread.interrupt();
        }
    }
}
