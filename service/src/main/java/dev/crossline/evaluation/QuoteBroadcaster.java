package dev.crossline.evaluation;

import dev.crossline.engine.Trade;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sends each symbol's last price to the browsers twice a second. Alerts are checked on every trade;
 * a person cannot read prices faster than this.
 */
@Component
class QuoteBroadcaster {
    private final PriceBoard prices;
    private final SimpMessagingTemplate browsers;

    QuoteBroadcaster(PriceBoard prices, SimpMessagingTemplate browsers) {
        this.prices = prices;
        this.browsers = browsers;
    }

    @Scheduled(fixedRate = 500)
    void send() {
        for (Trade trade : prices.takeChanged()) {
            browsers.convertAndSend("/topic/quotes/" + trade.symbol(), Quote.of(trade));
        }
    }
}
