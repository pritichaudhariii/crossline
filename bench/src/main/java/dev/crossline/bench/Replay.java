package dev.crossline.bench;

import com.zaxxer.hikari.HikariDataSource;
import dev.crossline.engine.Alert;
import dev.crossline.engine.AlertMatcher;
import dev.crossline.engine.Direction;
import dev.crossline.engine.Evaluator;
import dev.crossline.engine.Trade;
import dev.crossline.engine.Transition;
import dev.crossline.evaluation.TransitionStore;
import dev.crossline.evaluation.TransitionWriter;
import dev.crossline.messaging.OutboxPublisher;
import dev.crossline.tape.Tape;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import org.HdrHistogram.Histogram;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Plays a tape into the evaluator, writer and publisher the service runs, at a multiple of its original speed.
 *
 * <p>Latency is counted from the moment a trade was due, not from when the replay got around to
 * sending it. If the evaluator falls behind, the queue fills and the replay is held up; counting from
 * the send time would leave that wait out and make a slow matcher look fast.
 */
final class Replay {
    /** @param speed multiple of real time, or 0 to send trades as fast as they are accepted */
    record Settings(double speed, long maxWallNanos, int queueCapacity, long warmupNanos,
                    int writers, int writeBatch, int parallelRequests, long snsNanos) {}

    static final class Result {
        final Histogram tradeLag = new Histogram(3);
        final Histogram toDecision = new Histogram(3);
        final Histogram toCommit = new Histogram(3);
        final Histogram toPublish = new Histogram(3);
        long[] tradesPerMinute;
        long[] maxLagPerMinute;
        long trades;
        long rearmed;
        long wallNanos;
        boolean completed;
        /** Combines the ids of all fired events regardless of order: equal if two runs fired the same alerts. */
        long firingsChecksum;
    }

    private static final String WARMUP = "WARMUP";
    private static final int WARMUP_ALERTS = 200;
    private static final long MINUTE = TimeUnit.MINUTES.toNanos(1);

    private final Tape tape;
    private final LocalDate day;
    private final List<AlertPopulation.Spec> alerts;
    private final Settings settings;
    private final Result result = new Result();
    private final AtomicLong saved = new AtomicLong();
    /** When the trade behind each fired alert was due, until the alert has been published. */
    private final Map<String, Long> unpublished = new ConcurrentHashMap<>();
    private long submitted; // evaluator thread
    private final long firstNanos;

    Replay(Tape tape, LocalDate day, List<AlertPopulation.Spec> alerts, Settings settings) {
        this.tape = tape;
        this.day = day;
        this.alerts = alerts;
        this.settings = settings;
        this.firstNanos = tape.nanosAt(0);
        int minutes = (int) ((tape.nanosAt(tape.size() - 1) - firstNanos) / MINUTE) + 1;
        result.tradesPerMinute = new long[minutes];
        result.maxLagPerMinute = new long[minutes];
    }

    Result run(AlertMatcher matcher, HikariDataSource database) throws InterruptedException {
        long midnight = TimeUnit.SECONDS.toNanos(day.atStartOfDay(ZoneId.of("America/New_York")).toEpochSecond());
        OutboxPublisher publisher = new OutboxPublisher(new JdbcTemplate(database), new TimedSns(settings.snsNanos(), this::onPublished),
                JsonMapper.shared(), "topic", settings.parallelRequests(), true);
        TransitionWriter writer = new TransitionWriter(new TransitionStore(database), (batch, savedNanos) -> {
            onSaved(batch, savedNanos);
            publisher.wakeUp();
        }, settings.writers(), settings.writeBatch());
        Evaluator evaluator = new Evaluator(matcher, settings.queueCapacity(), t -> {
            submitted++;
            if (t.kind() == Transition.Kind.FIRED && t.alertId() > 0) unpublished.put(t.eventId(), t.trade().receivedNanos());
            writer.submit(t);
        }, t -> onEvaluated(t, midnight));
        writer.start();
        publisher.start();
        evaluator.start();
        try {
            for (int i = 0; i < alerts.size(); i++) {
                AlertPopulation.Spec a = alerts.get(i);
                evaluator.add(new Alert(i + 1, a.symbol(), a.direction(), a.threshold(), a.band(), true, 0));
            }
            warmUp(evaluator, writer);
            send(evaluator, midnight);
        } finally {
            evaluator.close();
            while (evaluator.isAlive()) TimeUnit.MILLISECONDS.sleep(100);
            writer.close();
            long giveUp = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
            while (!unpublished.isEmpty() && System.nanoTime() < giveUp) TimeUnit.MILLISECONDS.sleep(20);
            publisher.stop();
        }
        if (!unpublished.isEmpty()) throw new IllegalStateException(unpublished.size() + " alerts were never published");
        if (evaluator.failure() != null) throw new IllegalStateException(evaluator.failure());
        if (saved.get() != submitted) throw new IllegalStateException(submitted + " transitions but " + saved.get() + " saved");
        return result;
    }

    /**
     * Lets the JIT compile the path before anything is measured, as it would be in a service that has
     * been up since before the open. Uses alerts of its own, which exist only in memory.
     */
    private void warmUp(Evaluator evaluator, TransitionWriter writer) throws InterruptedException {
        for (int i = 0; i < WARMUP_ALERTS; i++) {
            evaluator.add(new Alert(-1 - i, WARMUP, Direction.ABOVE, 1_000_000 + i, 100, true, 0));
        }
        long end = System.nanoTime() + settings.warmupNanos();
        for (int i = 0; System.nanoTime() < end; i++) {
            evaluator.onTrade(new Trade(WARMUP, i % 50 == 0 ? 1_100_000 : i % 50 == 25 ? 900_000 : 999_950, -1, System.nanoTime()));
            LockSupport.parkNanos(20_000);
        }
        for (int i = 0; i < WARMUP_ALERTS; i++) evaluator.remove(-1 - i);
        while (evaluator.backlog() > 0 || writer.backlog() > 0) TimeUnit.MILLISECONDS.sleep(10);
        TimeUnit.MILLISECONDS.sleep(500);
    }

    private void send(Evaluator evaluator, long midnight) throws InterruptedException {
        long start = System.nanoTime();
        int i = 0;
        for (; i < tape.size(); i++) {
            long now = System.nanoTime();
            if (now - start > settings.maxWallNanos()) break;
            long due = settings.speed() == 0 ? now : start + (long) ((tape.nanosAt(i) - firstNanos) / settings.speed());
            while (now < due) {
                if (due - now > 100_000) LockSupport.parkNanos(due - now - 60_000);
                else Thread.onSpinWait();
                now = System.nanoTime();
            }
            evaluator.onTrade(new Trade(tape.symbolAt(i), tape.priceAt(i), midnight + tape.nanosAt(i), due));
        }
        while (evaluator.backlog() > 0) TimeUnit.MILLISECONDS.sleep(1);
        result.wallNanos = System.nanoTime() - start;
        result.completed = i == tape.size();
    }

    private void onEvaluated(Trade trade, long midnight) {
        if (trade.tradedAtEpochNanos() < 0) return;
        long lag = System.nanoTime() - trade.receivedNanos();
        result.tradeLag.recordValue(Math.max(0, lag));
        int minute = (int) ((trade.tradedAtEpochNanos() - midnight - firstNanos) / MINUTE);
        result.tradesPerMinute[minute]++;
        result.maxLagPerMinute[minute] = Math.max(result.maxLagPerMinute[minute], lag);
        result.trades++;
    }

    private synchronized void onSaved(List<Transition> batch, long savedNanos) {
        saved.addAndGet(batch.size());
        for (Transition t : batch) {
            if (t.trade().tradedAtEpochNanos() < 0) continue;
            if (t.kind() == Transition.Kind.REARMED) {
                result.rearmed++;
                continue;
            }
            result.toDecision.recordValue(Math.max(0, t.decidedNanos() - t.trade().receivedNanos()));
            result.toCommit.recordValue(Math.max(0, savedNanos - t.trade().receivedNanos()));
            result.firingsChecksum += mix(t.alertId() * 1_000_003 + t.firing()) ^ t.price();
        }
    }

    private synchronized void onPublished(String eventId, long answeredNanos) {
        Long due = unpublished.remove(eventId);
        if (due != null) result.toPublish.recordValue(Math.max(0, answeredNanos - due));
    }

    private static long mix(long x) {
        x = (x ^ (x >>> 33)) * 0xff51afd7ed558ccdL;
        x = (x ^ (x >>> 33)) * 0xc4ceb9fe1a85ec53L;
        return x ^ (x >>> 33);
    }
}
