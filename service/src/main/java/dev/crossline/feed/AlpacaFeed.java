package dev.crossline.feed;

import dev.crossline.CrosslineProperties;
import dev.crossline.engine.Price;
import dev.crossline.engine.Trade;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Live trades from Alpaca's market-data stream (IEX on the free plan).
 *
 * <p>One thread owns the connection: it connects, logs in, subscribes, waits for the connection to end
 * and starts over with growing pauses. Messages are read one at a time, so a blocked
 * {@link TradeSink} stops the reading and the pressure reaches Alpaca through TCP.
 *
 * <p>Protocol: https://docs.alpaca.markets/docs/real-time-stock-pricing-data
 */
final class AlpacaFeed implements TradeFeed {
    private static final Logger log = LoggerFactory.getLogger(AlpacaFeed.class);

    /**
     * Sale conditions that do not set a stock's last price: odd lots, average-price and derivatively
     * priced trades, late and out-of-sequence reports, extended-hours and next-day settlement prints.
     * Alerting on them would fire on prices the market was not trading at.
     */
    private static final Set<String> NOT_A_LAST_PRICE =
            Set.of("C", "H", "I", "M", "N", "P", "Q", "R", "T", "U", "V", "W", "Z", "4", "7", "9");

    private static final Duration SILENCE_LIMIT = Duration.ofSeconds(60);

    private final CrosslineProperties.Alpaca settings;
    private final TradeSink sink;
    private final JsonMapper json;
    private final Thread thread = new Thread(this::run, "alpaca-feed");
    private final Object subscriptionLock = new Object();
    private Set<String> wanted = Set.of();
    private Set<String> subscribed = Set.of();
    private WebSocket ready; // set once logged in
    private volatile boolean running = true;

    AlpacaFeed(CrosslineProperties.Alpaca settings, TradeSink sink, JsonMapper json) {
        if (settings.keyId() == null || settings.keyId().isBlank()
                || settings.secretKey() == null || settings.secretKey().isBlank()) {
            throw new IllegalStateException("The alpaca feed needs ALPACA_KEY_ID and ALPACA_SECRET_KEY.");
        }
        this.settings = settings;
        this.sink = sink;
        this.json = json;
    }

    @Override public void start() { thread.start(); }
    @Override public boolean supports(String symbol) { return true; }
    @Override public int maxSymbols() { return settings.maxSymbols(); }

    @Override
    public void stop() {
        running = false;
        thread.interrupt();
    }

    @Override
    public void follow(Set<String> symbols) {
        synchronized (subscriptionLock) {
            wanted = Set.copyOf(symbols);
            if (ready != null) syncSubscriptions();
        }
    }

    private void run() {
        long pause = 1;
        try (HttpClient http = HttpClient.newHttpClient()) {
            while (running) {
                Connection connection = new Connection();
                WebSocket socket = null;
                try {
                    socket = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
                            .buildAsync(URI.create(settings.url()), connection).get(15, TimeUnit.SECONDS);
                    connection.awaitEnd(socket);
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception e) {
                    log.warn("Cannot connect to the market-data stream: {}", e.toString());
                } finally {
                    synchronized (subscriptionLock) {
                        ready = null;
                        subscribed = Set.of();
                    }
                    if (socket != null) socket.abort();
                }
                pause = connection.loggedIn ? 1 : Math.min(pause * 2, 60);
                log.info("Reconnecting to the market-data stream in {} s", pause);
                TimeUnit.SECONDS.sleep(pause);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Sends the difference between what is wanted and what is subscribed. Needs subscriptionLock. */
    private void syncSubscriptions() {
        Set<String> add = new HashSet<>(wanted);
        add.removeAll(subscribed);
        Set<String> drop = new HashSet<>(subscribed);
        drop.removeAll(wanted);
        // Drop first: the plan's symbol limit counts what is subscribed at that moment.
        if (!drop.isEmpty()) send(ready, Map.of("action", "unsubscribe", "trades", drop));
        if (!add.isEmpty()) send(ready, Map.of("action", "subscribe", "trades", add));
        subscribed = wanted;
    }

    private void send(WebSocket socket, Map<String, ?> message) {
        // The JDK client refuses a second send while one is in flight.
        socket.sendText(json.writeValueAsString(message), true).orTimeout(10, TimeUnit.SECONDS).join();
    }

    private final class Connection implements WebSocket.Listener {
        private final StringBuilder partial = new StringBuilder();
        private final CountDownLatch ended = new CountDownLatch(1);
        private volatile long lastMessageNanos = System.nanoTime();
        private volatile boolean loggedIn;

        /** Returns when the connection is over, or when it has gone quiet and does not answer a ping. */
        void awaitEnd(WebSocket socket) throws InterruptedException {
            while (!ended.await(15, TimeUnit.SECONDS)) {
                if (System.nanoTime() - lastMessageNanos > SILENCE_LIMIT.toNanos()) {
                    log.warn("No answer from the market-data stream for {} s", SILENCE_LIMIT.toSeconds());
                    return;
                }
                synchronized (subscriptionLock) {
                    socket.sendPing(ByteBuffer.allocate(0));
                }
            }
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            long receivedNanos = System.nanoTime();
            lastMessageNanos = receivedNanos;
            partial.append(data);
            if (last) {
                String text = partial.toString();
                partial.setLength(0);
                try {
                    for (JsonNode message : json.readTree(text)) onMessage(socket, message, receivedNanos);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    ended.countDown();
                } catch (RuntimeException e) {
                    log.error("Unreadable message from the market-data stream: {}", text, e);
                }
            }
            socket.request(1);
            return null;
        }

        private void onMessage(WebSocket socket, JsonNode m, long receivedNanos) throws InterruptedException {
            switch (m.path("T").asString("")) {
                case "t" -> {
                    if (!setsLastPrice(m.path("c"))) return;
                    Instant at = Instant.parse(m.path("t").asString());
                    sink.accept(new Trade(m.path("S").asString(), Price.fromDecimal(m.path("p").decimalValue()),
                            TimeUnit.SECONDS.toNanos(at.getEpochSecond()) + at.getNano(), receivedNanos));
                }
                case "success" -> {
                    String step = m.path("msg").asString("");
                    if (step.equals("connected")) {
                        Map<String, String> login = new LinkedHashMap<>();
                        login.put("action", "auth");
                        login.put("key", settings.keyId());
                        login.put("secret", settings.secretKey());
                        synchronized (subscriptionLock) {
                            send(socket, login);
                        }
                    } else if (step.equals("authenticated")) {
                        loggedIn = true;
                        synchronized (subscriptionLock) {
                            ready = socket;
                            syncSubscriptions();
                        }
                        log.info("Logged in to the market-data stream");
                    }
                }
                case "error" -> {
                    log.error("Market-data stream error {}: {}", m.path("code").asInt(0), m.path("msg").asString(""));
                    // 402 to 406 are login and connection-limit errors: nothing more will come on this connection.
                    int code = m.path("code").asInt(0);
                    if (code >= 402 && code <= 406 && code != 405) ended.countDown();
                }
                default -> { }
            }
        }

        @Override
        public CompletionStage<?> onPong(WebSocket socket, ByteBuffer message) {
            lastMessageNanos = System.nanoTime();
            socket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
            log.warn("Market-data stream closed: {} {}", status, reason);
            ended.countDown();
            return null;
        }

        @Override
        public void onError(WebSocket socket, Throwable error) {
            log.warn("Market-data stream failed: {}", error.toString());
            ended.countDown();
        }
    }

    static boolean setsLastPrice(JsonNode conditions) {
        for (JsonNode c : conditions) {
            if (NOT_A_LAST_PRICE.contains(c.asString("").trim())) return false;
        }
        return true;
    }
}
