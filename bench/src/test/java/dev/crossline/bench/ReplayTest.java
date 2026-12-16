package dev.crossline.bench;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import dev.crossline.engine.AlertMatcher;
import dev.crossline.engine.FullScanMatcher;
import dev.crossline.engine.SortedMatcher;
import dev.crossline.engine.SymbolScanMatcher;
import dev.crossline.tape.Tape;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

class ReplayTest {
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    private static HikariDataSource database;

    @BeforeAll
    static void start() {
        POSTGRES.start();
        database = BenchDatabase.open(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    @AfterAll
    static void stop() {
        database.close();
        POSTGRES.stop();
    }

    private static Replay.Settings speed(double speed, long maxSeconds) {
        return new Replay.Settings(speed, TimeUnit.SECONDS.toNanos(maxSeconds), 1024, TimeUnit.MILLISECONDS.toNanos(200),
                3, 500, 20, TimeUnit.MILLISECONDS.toNanos(2));
    }

    @Test
    void everyMatcherFiresTheSameAlertsAndTheDatabaseHasThemAll() throws Exception {
        Tape tape = SyntheticTape.generate(100_000, 1);
        List<AlertPopulation.Spec> alerts = AlertPopulation.generate(tape, 2_000, 1);
        Long checksum = null;
        for (AlertMatcher matcher : List.of(new FullScanMatcher(), new SymbolScanMatcher(), new SortedMatcher())) {
            BenchDatabase.reset(database, alerts);
            Replay.Result result = new Replay(tape, LocalDate.of(2025, 12, 9), alerts, speed(0, 60)).run(matcher, database);
            assertThat(result.completed).isTrue();
            assertThat(result.trades).isEqualTo(100_000);
            assertThat(result.toCommit.getTotalCount()).isGreaterThan(500);
            if (checksum == null) checksum = result.firingsChecksum;
            assertThat(result.firingsChecksum).as(matcher.getClass().getSimpleName()).isEqualTo(checksum);
            try (var c = database.getConnection(); var s = c.createStatement();
                 ResultSet r = s.executeQuery("select (select count(*) from outbox), (select sum(firings) from alert)")) {
                r.next();
                assertThat(r.getLong(1)).isEqualTo(result.toCommit.getTotalCount());
                assertThat(r.getLong(2)).isEqualTo(result.toCommit.getTotalCount());
                assertThat(result.toPublish.getTotalCount()).isEqualTo(result.toCommit.getTotalCount());
            }
        }
    }

    /** A matcher slower than the tape has to show up as lag, even though the replay itself is held up. */
    @Test
    void waitingInTheReplayCountsAsLatency() throws Exception {
        Tape tape = SyntheticTape.generate(4_000, 1);
        AlertMatcher slow = new AlertMatcher() {
            @Override public void add(dev.crossline.engine.Alert alert) {}
            @Override public boolean remove(long alertId) { return false; }
            @Override public int size() { return 0; }
            @Override public void onTrade(String symbol, long price, Listener listener) {
                if (symbol.equals("WARMUP")) return;
                long end = System.nanoTime() + 1_000_000;
                while (System.nanoTime() < end) Thread.onSpinWait();
            }
        };
        BenchDatabase.reset(database, List.of());
        // 6.5 hours in 2 seconds is one trade every 0.5 ms; the matcher needs 1 ms, so it ends about 2 s behind.
        Replay.Result result = new Replay(tape, LocalDate.of(2025, 12, 9), List.of(), speed(23_400 / 2.0, 60)).run(slow, database);
        assertThat(result.tradeLag.getMaxValue() / 1e9).isBetween(1.7, 4.0);
    }

    @Test
    void thePopulationFollowsTradingActivityAndIsRepeatable() {
        Tape tape = SyntheticTape.generate(50_000, 1);
        List<AlertPopulation.Spec> alerts = AlertPopulation.generate(tape, 10_000, 5);
        assertThat(alerts).isEqualTo(AlertPopulation.generate(tape, 10_000, 5)).hasSize(10_000);
        long busiest = alerts.stream().filter(a -> a.symbol().equals("SYM0")).count();
        long quiet = alerts.stream().filter(a -> a.symbol().equals("SYM400")).count();
        assertThat(busiest).isGreaterThan(10 * Math.max(1, quiet));
    }
}
