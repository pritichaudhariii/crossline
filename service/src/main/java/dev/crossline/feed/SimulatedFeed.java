package dev.crossline.feed;

import dev.crossline.CrosslineProperties;
import dev.crossline.engine.Trade;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Made-up trades for a fixed list of symbols: a random walk pulled gently back to its start. */
final class SimulatedFeed implements TradeFeed {
    private static final Map<String, Double> START = new LinkedHashMap<>();

    static {
        Object[][] symbols = {
            {"AAPL", 270.0}, {"MSFT", 480.0}, {"NVDA", 180.0}, {"AMZN", 225.0}, {"GOOGL", 310.0}, {"META", 650.0},
            {"TSLA", 440.0}, {"AMD", 215.0}, {"NFLX", 95.0}, {"AVGO", 360.0}, {"COST", 880.0}, {"JPM", 315.0},
            {"DIS", 110.0}, {"KO", 70.0}, {"INTC", 38.0}, {"QQQ", 615.0}, {"SPY", 680.0}, {"F", 13.5}};
        for (Object[] s : symbols) START.put((String) s[0], (Double) s[1]);
    }

    private final CrosslineProperties.Simulated settings;
    private final TradeSink sink;
    private final Thread thread = new Thread(this::run, "simulated-feed");
    private volatile boolean running = true;

    SimulatedFeed(CrosslineProperties.Simulated settings, TradeSink sink) {
        this.settings = settings;
        this.sink = sink;
    }

    @Override public void start() { thread.start(); }
    @Override public void follow(Set<String> symbols) {}
    @Override public boolean supports(String symbol) { return START.containsKey(symbol); }
    @Override public int maxSymbols() { return START.size(); }

    @Override
    public void stop() {
        running = false;
        thread.interrupt();
    }

    private void run() {
        Random random = new Random();
        List<String> symbols = new ArrayList<>(START.keySet());
        Map<String, Double> prices = new LinkedHashMap<>(START);
        long gap = TimeUnit.SECONDS.toNanos(1) / settings.tradesPerSecond();
        try {
            while (running) {
                String symbol = symbols.get(random.nextInt(symbols.size()));
                double start = START.get(symbol);
                double drift = 0.001 * Math.log(start / prices.get(symbol));
                double price = prices.get(symbol) * Math.exp(drift + settings.volatility() * random.nextGaussian());
                prices.put(symbol, price);
                Instant now = Instant.now();
                long cents = Math.round(price * 100);
                sink.accept(new Trade(symbol, cents * 100,
                        TimeUnit.SECONDS.toNanos(now.getEpochSecond()) + now.getNano(), System.nanoTime()));
                TimeUnit.NANOSECONDS.sleep(gap);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
