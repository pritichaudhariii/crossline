package dev.crossline.bench;

import com.zaxxer.hikari.HikariDataSource;
import dev.crossline.engine.AlertMatcher;
import dev.crossline.engine.FullScanMatcher;
import dev.crossline.engine.SortedMatcher;
import dev.crossline.engine.SymbolScanMatcher;
import dev.crossline.tape.Tape;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.HdrHistogram.Histogram;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Command line around {@link Replay}. Run without arguments for the options. */
public final class BenchMain {
    private BenchMain() {}

    public static void main(String[] args) throws Exception {
        Map<String, String> options = new HashMap<>(Map.of(
                "alerts", "100000", "speed", "10", "from", "09:30", "to", "16:00", "seed", "1", "max-minutes", "90",
                "warmup-seconds", "20", "queue", "65536", "db", "jdbc:postgresql://localhost:5432/bench",
                "db-user", "bench"));
        options.putAll(Map.of("db-password", "bench", "matcher", "sorted", "day", "2025-12-09",
                "writers", "4", "write-batch", "500", "parallel-requests", "20", "sns-ms", "20"));
        for (String arg : args) {
            String[] kv = arg.replaceFirst("^--", "").split("=", 2);
            if (kv.length != 2) throw new IllegalArgumentException("expected --name=value, got " + arg);
            options.put(kv[0], kv[1]);
        }
        if (!options.containsKey("tape") || !options.containsKey("out")) {
            System.err.println("usage: --tape=FILE --out=FILE.json [--name=value ...]   defaults: " + options);
            System.exit(2);
        }

        Tape tape = Tape.read(Path.of(options.get("tape")))
                .between(LocalTime.parse(options.get("from")).toNanoOfDay(), LocalTime.parse(options.get("to")).toNanoOfDay());
        List<AlertPopulation.Spec> alerts = AlertPopulation.generate(tape, Integer.parseInt(options.get("alerts")), Long.parseLong(options.get("seed")));
        AlertMatcher matcher = switch (options.get("matcher")) {
            case "full-scan" -> new FullScanMatcher();
            case "symbol-scan" -> new SymbolScanMatcher();
            case "sorted" -> new SortedMatcher();
            default -> throw new IllegalArgumentException("unknown matcher " + options.get("matcher"));
        };
        Replay.Settings settings = new Replay.Settings(Double.parseDouble(options.get("speed")),
                TimeUnit.MINUTES.toNanos(Long.parseLong(options.get("max-minutes"))), Integer.parseInt(options.get("queue")),
                TimeUnit.SECONDS.toNanos(Long.parseLong(options.get("warmup-seconds"))),
                Integer.parseInt(options.get("writers")), Integer.parseInt(options.get("write-batch")),
                Integer.parseInt(options.get("parallel-requests")), TimeUnit.MILLISECONDS.toNanos(Long.parseLong(options.get("sns-ms"))));

        Replay.Result result;
        try (HikariDataSource database = BenchDatabase.open(options.get("db"), options.get("db-user"), options.get("db-password"))) {
            BenchDatabase.reset(database, alerts);
            result = new Replay(tape, LocalDate.parse(options.get("day")), alerts, settings).run(matcher, database);
        }

        Map<String, Integer> perSymbol = new HashMap<>();
        alerts.forEach(a -> perSymbol.merge(a.symbol(), 1, Integer::sum));

        Map<String, Object> report = new LinkedHashMap<>();
        for (String key : List.of("matcher", "day", "from", "to", "alerts", "speed", "seed", "queue",
                "writers", "write-batch", "parallel-requests", "sns-ms")) report.put(key, options.get(key));
        report.put("completed", result.completed);
        report.put("tapeTrades", tape.size());
        report.put("tradesEvaluated", result.trades);
        report.put("symbolsWithAlerts", perSymbol.size());
        report.put("mostAlertsOnOneSymbol", perSymbol.values().stream().mapToInt(i -> i).max().orElse(0));
        report.put("firings", result.toCommit.getTotalCount());
        report.put("rearmed", result.rearmed);
        report.put("firingsChecksum", Long.toHexString(result.firingsChecksum));
        report.put("wallSeconds", result.wallNanos / 1e9);
        report.put("tradesPerSecond", Math.round(result.trades / (result.wallNanos / 1e9)));
        report.put("busiestMinuteTrades", Arrays.stream(result.tradesPerMinute).max().orElse(0));
        report.put("tradeLagMs", percentiles(result.tradeLag));
        report.put("tradeToDecisionMs", percentiles(result.toDecision));
        report.put("tradeToCommitMs", percentiles(result.toCommit));
        report.put("tradeToPublishMs", percentiles(result.toPublish));
        report.put("java", System.getProperty("java.vm.name") + " " + System.getProperty("java.version"));
        report.put("cpus", Runtime.getRuntime().availableProcessors());
        report.put("cpuModel", cpuModel());
        report.put("tradesPerMinute", result.tradesPerMinute);
        report.put("maxLagMsPerMinute", Arrays.stream(result.maxLagPerMinute).mapToDouble(n -> Math.round(n / 1e3) / 1e3).toArray());

        JsonMapper json = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
        Files.writeString(Path.of(options.get("out")), json.writeValueAsString(report) + "\n");
        report.keySet().removeAll(List.of("tradesPerMinute", "maxLagMsPerMinute"));
        System.out.println(json.writeValueAsString(report));
    }

    private static Map<String, Double> percentiles(Histogram h) {
        Map<String, Double> p = new LinkedHashMap<>();
        if (h.getTotalCount() == 0) return p;
        for (double q : new double[] {50, 90, 99, 99.9}) p.put("p" + (q == 99.9 ? "99.9" : String.valueOf((int) q)), ms(h.getValueAtPercentile(q)));
        p.put("max", ms(h.getMaxValue()));
        return p;
    }

    private static double ms(long nanos) {
        return Math.round(nanos / 1e3) / 1e3;
    }

    private static String cpuModel() {
        try (var lines = Files.lines(Path.of("/proc/cpuinfo"))) {
            return lines.filter(l -> l.startsWith("model name")).findFirst().map(l -> l.split(":", 2)[1].trim()).orElse("unknown");
        } catch (java.io.IOException e) {
            return System.getProperty("os.arch");
        }
    }
}
