package dev.crossline;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("crossline")
public record CrosslineProperties(
        @NotBlank @Size(min = 32) String jwtSecret,
        @NotNull Duration tokenLifetime,
        @Valid @NotNull Feed feed,
        @Valid @NotNull Evaluator evaluator,
        @Valid @NotNull Messaging messaging) {

    public enum FeedMode { SIMULATED, ALPACA, NONE }

    public record Feed(@NotNull FeedMode mode, @Valid @NotNull Alpaca alpaca, @Valid @NotNull Simulated simulated) {}

    public record Alpaca(@NotBlank String url, String keyId, String secretKey, @Min(1) int maxSymbols) {}

    public record Simulated(@Min(1) int tradesPerSecond, double volatility) {}

    public record Evaluator(@Min(1) int queueCapacity, @Min(1) int writers, @Min(1) int writeBatch) {}

    public record Messaging(boolean enabled, @NotBlank String region, String endpoint, @NotBlank String topicArn,
                            @NotBlank String pushQueue, @NotBlank String historyQueue, @Min(1) int parallelRequests) {}
}
