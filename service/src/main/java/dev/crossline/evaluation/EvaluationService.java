package dev.crossline.evaluation;

import dev.crossline.CrosslineProperties;
import dev.crossline.engine.Alert;
import dev.crossline.engine.Direction;
import dev.crossline.engine.Evaluator;
import dev.crossline.engine.SortedMatcher;
import dev.crossline.engine.Trade;
import dev.crossline.engine.Transition;
import dev.crossline.feed.TradeFeed;
import dev.crossline.feed.TradeSink;
import dev.crossline.messaging.OutboxPublisher;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Wires feed, evaluator and writer together and owns their start and stop order.
 *
 * <p>The web server starts in a later lifecycle phase, so every alert in the database is loaded before
 * the first request can add another one.
 */
@Service
public class EvaluationService implements TradeSink, SmartLifecycle, HealthIndicator {
    private static final Logger log = LoggerFactory.getLogger(EvaluationService.class);

    private final JdbcTemplate jdbc;
    private final ObjectProvider<TradeFeed> feed; // lazily: the feed needs this class as its sink
    private final ObjectProvider<FollowedSymbols> followed;
    private final OutboxPublisher publisher;
    private final Evaluator evaluator;
    private final TransitionWriter writer;
    private final Timer toDecision;
    private final Timer toCommit;
    private volatile boolean running;

    EvaluationService(CrosslineProperties properties, DataSource database, JdbcTemplate jdbc, PriceBoard prices,
                      ObjectProvider<TradeFeed> feed, ObjectProvider<FollowedSymbols> followed,
                      OutboxPublisher publisher, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.feed = feed;
        this.followed = followed;
        this.publisher = publisher;
        this.toDecision = Timer.builder("crossline.trade.to.decision")
                .description("From receiving a trade to deciding that it fires an alert").register(metrics);
        this.toCommit = Timer.builder("crossline.trade.to.commit")
                .description("From receiving a trade to the fired alert being saved").register(metrics);
        Counter trades = Counter.builder("crossline.trades").description("Trades evaluated").register(metrics);

        this.writer = new TransitionWriter(new TransitionStore(database), this::onSaved,
                properties.evaluator().writers(), properties.evaluator().writeBatch());
        this.evaluator = new Evaluator(new SortedMatcher(), properties.evaluator().queueCapacity(), writer::submit, trade -> {
            prices.update(trade);
            trades.increment();
        });
        Gauge.builder("crossline.evaluator.backlog", evaluator, Evaluator::backlog)
                .description("Trades and alert changes waiting for the evaluator").register(metrics);
        Gauge.builder("crossline.writer.backlog", writer, TransitionWriter::backlog)
                .description("Alert changes waiting to be saved").register(metrics);
    }

    @Override
    public void accept(Trade trade) throws InterruptedException {
        evaluator.onTrade(trade);
    }

    private void onSaved(List<Transition> batch, long savedNanos) {
        boolean fired = false;
        for (Transition t : batch) {
            if (t.kind() != Transition.Kind.FIRED) continue;
            fired = true;
            toDecision.record(t.decidedNanos() - t.trade().receivedNanos(), TimeUnit.NANOSECONDS);
            toCommit.record(savedNanos - t.trade().receivedNanos(), TimeUnit.NANOSECONDS);
        }
        if (fired) publisher.wakeUp();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onAlertChange(AlertChange change) throws InterruptedException {
        switch (change) {
            case AlertChange.Created created -> evaluator.add(created.alert());
            case AlertChange.Deleted deleted -> evaluator.remove(deleted.alertId());
        }
    }

    @Override
    public void start() {
        writer.start();
        evaluator.start();
        int[] loaded = {0};
        jdbc.query("select id, symbol, direction, threshold, band, armed, firings from alert order by id", row -> {
            try {
                evaluator.add(new Alert(row.getLong("id"), row.getString("symbol"),
                        Direction.valueOf(row.getString("direction")), row.getLong("threshold"), row.getLong("band"),
                        row.getBoolean("armed"), row.getInt("firings")));
                loaded[0]++;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while loading alerts", e);
            }
        });
        log.info("Loaded {} alerts", loaded[0]);
        followed.getObject().refresh();
        feed.getObject().start();
        running = true;
    }

    @Override
    public void stop() {
        running = false;
        feed.getObject().stop();
        try {
            evaluator.close();
            writer.close();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return 0;
    }

    @Override
    public Health health() {
        if (!evaluator.isAlive()) return Health.down().withDetail("evaluator", "stopped").build();
        if (writer.problem() != null) return Health.down().withDetail("writer", writer.problem()).build();
        return Health.up().build();
    }
}
