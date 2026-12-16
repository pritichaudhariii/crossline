package dev.crossline.feed;

import dev.crossline.CrosslineProperties;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration
class FeedConfig {

    @Bean(destroyMethod = "") // EvaluationService stops the feed, before it stops the evaluator
    TradeFeed tradeFeed(CrosslineProperties properties, TradeSink sink, JsonMapper json) {
        return switch (properties.feed().mode()) {
            case SIMULATED -> new SimulatedFeed(properties.feed().simulated(), sink);
            case ALPACA -> new AlpacaFeed(properties.feed().alpaca(), sink, json);
            case NONE -> new SilentFeed();
        };
    }

    /** Delivers nothing. Tests push trades into the sink themselves. */
    private static final class SilentFeed implements TradeFeed {
        @Override public void start() {}
        @Override public void follow(Set<String> symbols) {}
        @Override public boolean supports(String symbol) { return true; }
        @Override public int maxSymbols() { return Integer.MAX_VALUE; }
        @Override public void stop() {}
    }
}
