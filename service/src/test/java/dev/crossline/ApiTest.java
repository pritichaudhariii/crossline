package dev.crossline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.crossline.engine.Trade;
import dev.crossline.evaluation.PriceBoard;
import dev.crossline.feed.TradeSink;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

class ApiTest extends IntegrationTest {
    @LocalServerPort int port;
    @Autowired TradeSink sink;
    @Autowired PriceBoard prices;
    ApiClient user;

    @BeforeEach
    void register() throws Exception {
        user = ApiClient.register(port);
    }

    private void trade(String symbol, double price) throws Exception {
        long units = Math.round(price * 10_000);
        sink.accept(new Trade(symbol, units, System.currentTimeMillis() * 1_000_000, System.nanoTime()));
        await().until(() -> prices.lastPrice(symbol).orElse(0) == units);
    }

    @Test
    void everythingButLoginNeedsAToken() throws Exception {
        ApiClient nobody = ApiClient.anonymous(port);
        for (String path : new String[] {"/api/me", "/api/alerts", "/api/alerts/history", "/api/watchlists"}) {
            assertThat(nobody.get(path).status()).as(path).isEqualTo(401);
        }
        assertThat(nobody.get("/actuator/health").status()).isEqualTo(200);
    }

    @Test
    void loginRejectsAWrongPasswordAndAnUnknownEmailAlike() throws Exception {
        ApiClient nobody = ApiClient.anonymous(port);
        var wrong = nobody.post("/api/auth/login", "{\"email\":\"%s\",\"password\":\"wrong-password\"}".formatted(user.email));
        var unknown = nobody.post("/api/auth/login", "{\"email\":\"nobody@example.com\",\"password\":\"wrong-password\"}");
        assertThat(wrong.status()).isEqualTo(401);
        assertThat(unknown.status()).isEqualTo(401);
        assertThat(wrong.body().get("detail")).isEqualTo(unknown.body().get("detail"));
    }

    @Test
    void anEmailCanBeRegisteredOnceWhateverItsCase() throws Exception {
        var again = ApiClient.anonymous(port).post("/api/auth/register",
                "{\"email\":\"%s\",\"password\":\"long-enough-password\"}".formatted(user.email.toUpperCase()));
        assertThat(again.status()).isEqualTo(409);
    }

    @Test
    void aPercentMoveBecomesAPriceMeasuredFromTheLastTrade() throws Exception {
        assertThat(user.post("/api/alerts", "{\"symbol\":\"PCTA\",\"percentMove\":-5}").status()).isEqualTo(409);
        trade("PCTA", 200);
        var alert = user.post("/api/alerts", "{\"symbol\":\"PCTA\",\"percentMove\":-5}").body();
        assertThat(alert.get("direction").asString()).isEqualTo("BELOW");
        assertThat(alert.get("price").decimalValue()).isEqualByComparingTo("190");
        assertThat(alert.get("referencePrice").decimalValue()).isEqualByComparingTo("200");
        assertThat(alert.get("rearmPrice").decimalValue()).isEqualByComparingTo("190.475");
    }

    @Test
    void anAlertAlreadyPastItsPriceWaits() throws Exception {
        trade("PAST", 101);
        var alert = user.post("/api/alerts", "{\"symbol\":\"PAST\",\"direction\":\"ABOVE\",\"price\":100}").body();
        assertThat(alert.get("armed").asBoolean()).isFalse();
    }

    @Test
    void rejectsAlertsThatMakeNoSense() throws Exception {
        for (String body : new String[] {
                "{\"symbol\":\"AAPL\"}",
                "{\"symbol\":\"AAPL\",\"direction\":\"ABOVE\"}",
                "{\"symbol\":\"AAPL\",\"direction\":\"ABOVE\",\"price\":-1}",
                "{\"symbol\":\"AAPL\",\"direction\":\"ABOVE\",\"price\":10,\"percentMove\":5}",
                "{\"symbol\":\"AAPL\",\"percentMove\":0}",
                "{\"symbol\":\"aapl; drop table\",\"direction\":\"ABOVE\",\"price\":10}"}) {
            assertThat(user.post("/api/alerts", body).status()).as(body).isEqualTo(400);
        }
        var sms = user.post("/api/alerts", "{\"symbol\":\"AAPL\",\"direction\":\"ABOVE\",\"price\":10,\"notifySms\":true}");
        assertThat(sms.status()).isEqualTo(422);
    }

    @Test
    void usersCannotTouchEachOthersData() throws Exception {
        long alert = user.post("/api/alerts", "{\"symbol\":\"AAPL\",\"direction\":\"ABOVE\",\"price\":10}").body().get("id").asLong();
        long list = user.post("/api/watchlists", "{\"name\":\"Tech\"}").body().get("id").asLong();
        ApiClient other = ApiClient.register(port);
        assertThat(other.delete("/api/alerts/" + alert).status()).isEqualTo(404);
        assertThat(other.put("/api/watchlists/" + list + "/symbols/AAPL", null).status()).isEqualTo(404);
        assertThat(other.delete("/api/watchlists/" + list).status()).isEqualTo(404);
        assertThat(user.get("/api/alerts").body()).hasSize(1);
        assertThat(user.delete("/api/alerts/" + alert).status()).isEqualTo(204);
    }

    @Test
    void watchlistsKeepTheirSymbolsAndShowLastPrices() throws Exception {
        trade("WTCH", 12.34);
        long list = user.post("/api/watchlists", "{\"name\":\"Tech\"}").body().get("id").asLong();
        assertThat(user.post("/api/watchlists", "{\"name\":\"Tech\"}").status()).isEqualTo(409);
        user.put("/api/watchlists/" + list + "/symbols/WTCH", null);
        user.put("/api/watchlists/" + list + "/symbols/WTCH", null);
        assertThat(user.put("/api/watchlists/" + list + "/symbols/not-a-symbol", null).status()).isEqualTo(400);
        var lists = user.get("/api/watchlists").body();
        assertThat(lists.get(0).get("symbols")).hasSize(1);
        assertThat(lists.get(0).get("quotes").get(0).get("price").decimalValue()).isEqualByComparingTo("12.34");
        assertThat(user.delete("/api/watchlists/" + list + "/symbols/WTCH").body().get("symbols")).isEmpty();
    }
}
