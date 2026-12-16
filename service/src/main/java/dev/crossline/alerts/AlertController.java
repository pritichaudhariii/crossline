package dev.crossline.alerts;

import dev.crossline.engine.Direction;
import dev.crossline.engine.Price;
import dev.crossline.evaluation.FollowedSymbols;
import dev.crossline.web.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/alerts")
class AlertController {
    private final AlertService alerts;
    private final FollowedSymbols followed;
    private final JdbcTemplate jdbc;

    AlertController(AlertService alerts, FollowedSymbols followed, JdbcTemplate jdbc) {
        this.alerts = alerts;
        this.followed = followed;
        this.jdbc = jdbc;
    }

    /** Either a direction and a price, or a percent move from the current price. */
    record NewAlert(
            @NotNull @Pattern(regexp = "[A-Z.]{1,8}") String symbol,
            Direction direction,
            @DecimalMin("0.01") @DecimalMax("1000000") @Digits(integer = 7, fraction = 4) BigDecimal price,
            @DecimalMin("-90") @DecimalMax("900") @Digits(integer = 3, fraction = 3) BigDecimal percentMove,
            @DecimalMin("0.01") @DecimalMax("10") BigDecimal rearmPercent,
            boolean notifyEmail,
            boolean notifySms) {

        @AssertTrue(message = "give a direction and a price, or a percent move that is not zero")
        boolean isEitherPriceOrPercent() {
            boolean level = direction != null && price != null;
            boolean percent = percentMove != null && percentMove.signum() != 0;
            return level ? percentMove == null : percent && direction == null && price == null;
        }
    }

    record AlertView(long id, String symbol, Direction direction, BigDecimal price, BigDecimal rearmPrice,
                     BigDecimal percentMove, BigDecimal referencePrice, boolean armed, int firings, Instant lastFiredAt,
                     boolean notifyEmail, boolean notifySms) {
        static AlertView of(PriceAlert a) {
            return new AlertView(a.id, a.symbol, a.direction, Price.toDecimal(a.threshold),
                    Price.toDecimal(a.toEngine().rearmLevel()), a.percentMove,
                    a.referencePrice == null ? null : Price.toDecimal(a.referencePrice),
                    a.armed, a.firings, a.lastFiredAt, a.notifyEmail, a.notifySms);
        }
    }

    record Firing(String eventId, long alertId, String symbol, Direction direction, BigDecimal threshold,
                  BigDecimal price, Instant tradedAt) {}

    @GetMapping
    List<AlertView> list(@AuthenticationPrincipal Jwt jwt) {
        return alerts.list(CurrentUser.id(jwt)).stream().map(AlertView::of).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    AlertView create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody NewAlert request) {
        PriceAlert alert = alerts.create(CurrentUser.id(jwt), request);
        followed.refresh();
        return AlertView.of(alert);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        alerts.delete(CurrentUser.id(jwt), id);
        followed.refresh();
    }

    /** Newest first. Pass the last {@code tradedAt} as {@code before} to get the next page. */
    @GetMapping("/history")
    List<Firing> history(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) Instant before,
                         @RequestParam(defaultValue = "50") int limit) {
        OffsetDateTime until = (before == null ? Instant.now().plusSeconds(3600) : before).atOffset(ZoneOffset.UTC);
        return jdbc.query("""
                select event_id, alert_id, symbol, direction, threshold, price, traded_at from alert_history
                where user_id = ? and traded_at < ? order by traded_at desc, event_id limit ?
                """,
                (r, n) -> new Firing(r.getString(1), r.getLong(2), r.getString(3), Direction.valueOf(r.getString(4)),
                        Price.toDecimal(r.getLong(5)), Price.toDecimal(r.getLong(6)),
                        r.getObject(7, OffsetDateTime.class).toInstant()),
                CurrentUser.id(jwt), until, Math.clamp(limit, 1, 200));
    }
}
