package dev.crossline.evaluation;

import dev.crossline.engine.Transition;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Takes transitions off the evaluator thread and saves them in batches, so a slow commit delays other
 * alerts and not the matching of trades. While the database is away it keeps the batch and retries;
 * once a queue is full the evaluator, and then the feed, waits.
 *
 * <p>Several threads save at the same time. An alert always belongs to the same one, so its changes are
 * saved in the order they happened.
 */
public final class TransitionWriter implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(TransitionWriter.class);
    private static final int QUEUED_PER_LANE = 10_000;

    /** Called by the thread that saved the batch, so it can be called by several at once. */
    public interface SavedListener {
        void saved(List<Transition> batch, long savedNanos);
    }

    private final TransitionStore store;
    private final SavedListener listener;
    private final int maxBatch;
    private final List<Lane> lanes;
    private volatile boolean running = true;

    public TransitionWriter(TransitionStore store, SavedListener listener, int threads, int maxBatch) {
        this.store = store;
        this.listener = listener;
        this.maxBatch = maxBatch;
        this.lanes = IntStream.range(0, threads).mapToObj(Lane::new).toList();
    }

    public void start() {
        lanes.forEach(lane -> lane.thread.start());
    }

    public void submit(Transition transition) throws InterruptedException {
        lanes.get(Math.floorMod(transition.alertId(), lanes.size())).queue.put(transition);
    }

    public int backlog() {
        return lanes.stream().mapToInt(lane -> lane.queue.size()).sum();
    }

    /** What is stopping writes right now, or null. */
    public String problem() {
        return lanes.stream().map(Lane::currentProblem).filter(Objects::nonNull).findFirst().orElse(null);
    }

    /** Saves what is queued, then stops. */
    @Override
    public void close() throws InterruptedException {
        running = false;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        for (Lane lane : lanes) {
            lane.thread.join(Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())));
            if (lane.thread.isAlive()) {
                log.error("Stopping with alert changes unsaved, {} still queued", lane.queue.size());
                lane.thread.interrupt();
            }
        }
    }

    private final class Lane {
        private final BlockingQueue<Transition> queue = new ArrayBlockingQueue<>(QUEUED_PER_LANE);
        private final Thread thread;
        private volatile String problem;

        Lane(int number) {
            thread = new Thread(this::run, "transition-writer-" + number);
        }

        String currentProblem() {
            return thread.isAlive() ? problem : "writer has stopped";
        }

        private void run() {
            try {
                while (running || !queue.isEmpty()) {
                    Transition first = queue.poll(100, TimeUnit.MILLISECONDS);
                    if (first == null) continue;
                    List<Transition> batch = new ArrayList<>();
                    batch.add(first);
                    queue.drainTo(batch, maxBatch - 1);
                    saveWithRetry(batch);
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
    }
}
