package dev.crossline.feed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.crossline.CrosslineProperties;
import dev.crossline.engine.Trade;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Runs the client against a local server that answers the way Alpaca documents its stream. */
class AlpacaFeedTest {
    private static final JsonMapper JSON = JsonMapper.shared();

    private static final class FakeAlpaca extends WebSocketServer {
        final List<String> received = new CopyOnWriteArrayList<>();
        final CountDownLatch started = new CountDownLatch(1);

        FakeAlpaca() {
            super(new InetSocketAddress("localhost", 0));
            setReuseAddr(true);
        }

        @Override public void onOpen(WebSocket socket, ClientHandshake handshake) {
            socket.send("[{\"T\":\"success\",\"msg\":\"connected\"}]");
        }

        @Override public void onMessage(WebSocket socket, String text) {
            JsonNode m = JSON.readTree(text);
            String action = m.get("action").asString();
            if (action.equals("auth")) {
                boolean good = m.get("key").asString().equals("id") && m.get("secret").asString().equals("secret");
                received.add(good ? "auth" : "bad auth");
                socket.send(good ? "[{\"T\":\"success\",\"msg\":\"authenticated\"}]"
                        : "[{\"T\":\"error\",\"code\":402,\"msg\":\"auth failed\"}]");
            } else {
                received.add(action + " " + m.get("trades").valueStream().map(JsonNode::asString).sorted().toList());
            }
        }

        @Override public void onClose(WebSocket socket, int code, String reason, boolean remote) {}
        @Override public void onError(WebSocket socket, Exception e) {}
        @Override public void onStart() { started.countDown(); }
    }

    private final FakeAlpaca server = new FakeAlpaca();
    private final List<Trade> trades = new CopyOnWriteArrayList<>();
    private AlpacaFeed feed;

    @BeforeEach
    void startServer() throws Exception {
        server.start();
        server.started.await();
    }

    @AfterEach
    void stop() throws Exception {
        if (feed != null) feed.stop();
        server.stop(1000);
    }

    private AlpacaFeed feed(String secret) {
        feed = new AlpacaFeed(new CrosslineProperties.Alpaca("ws://localhost:" + server.getPort(), "id", secret, 30), trades::add, JSON);
        return feed;
    }

    @Test
    void logsInSubscribesAndReadsTrades() {
        feed("secret").follow(Set.of("AAPL"));
        feed.start();
        await().until(() -> server.received.equals(List.of("auth", "subscribe [AAPL]")));
        server.broadcast("""
                [{"T":"t","i":1,"S":"AAPL","x":"V","p":187.305,"s":100,"t":"2026-12-15T15:30:00.123456789Z","c":["@"],"z":"C"},
                 {"T":"t","i":2,"S":"AAPL","x":"V","p":250.00,"s":3,"t":"2026-12-15T15:30:00.2Z","c":["@","I"],"z":"C"}]""");
        await().until(() -> !trades.isEmpty());
        assertThat(trades).singleElement().satisfies(t -> { // the odd lot is not a last price
            assertThat(t.symbol()).isEqualTo("AAPL");
            assertThat(t.price()).isEqualTo(1_873_050);
            assertThat(t.tradedAtEpochNanos() % 1_000_000_000).isEqualTo(123_456_789);
        });
    }

    @Test
    void sendsOnlyTheDifferenceWhenTheSymbolsChange() {
        feed("secret").follow(Set.of("AAPL", "MSFT"));
        feed.start();
        await().until(() -> server.received.size() == 2);
        feed.follow(Set.of("MSFT", "NVDA"));
        await().until(() -> server.received.size() == 4);
        assertThat(server.received).containsExactly(
                "auth", "subscribe [AAPL, MSFT]", "unsubscribe [AAPL]", "subscribe [NVDA]");
    }

    @Test
    void reconnectsAndSubscribesAgain() {
        feed("secret").follow(Set.of("AAPL"));
        feed.start();
        await().until(() -> server.received.size() == 2);
        server.getConnections().forEach(c -> c.close(1011, "maintenance"));
        await().until(() -> server.received.size() == 4);
        assertThat(server.received.subList(2, 4)).containsExactly("auth", "subscribe [AAPL]");
    }

    @Test
    void doesNotSubscribeAfterAFailedLogin() throws Exception {
        feed("wrong").follow(Set.of("AAPL"));
        feed.start();
        await().until(() -> server.received.contains("bad auth"));
        Thread.sleep(300);
        assertThat(server.received).allMatch("bad auth"::equals);
    }

    @Test
    void refusesToStartWithoutKeys() {
        assertThatThrownBy(() -> feed("")).hasMessageContaining("ALPACA_KEY_ID");
    }
}
