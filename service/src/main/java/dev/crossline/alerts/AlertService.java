package dev.crossline.alerts;

import dev.crossline.account.AppUserRepository;
import dev.crossline.engine.Direction;
import dev.crossline.engine.Price;
import dev.crossline.evaluation.AlertChange;
import dev.crossline.evaluation.FollowedSymbols;
import dev.crossline.evaluation.PriceBoard;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.OptionalLong;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class AlertService {
    static final int MAX_ALERTS_PER_USER = 200;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal DEFAULT_REARM_PERCENT = new BigDecimal("0.25");
    private static final long ONE_CENT = 100;

    private final PriceAlertRepository alerts;
    private final AppUserRepository users;
    private final PriceBoard prices;
    private final FollowedSymbols followed;
    private final ApplicationEventPublisher events;

    AlertService(PriceAlertRepository alerts, AppUserRepository users, PriceBoard prices, FollowedSymbols followed,
                 ApplicationEventPublisher events) {
        this.alerts = alerts;
        this.users = users;
        this.prices = prices;
        this.followed = followed;
        this.events = events;
    }

    List<PriceAlert> list(long userId) {
        return alerts.findByUserIdOrderById(userId);
    }

    @Transactional
    PriceAlert create(long userId, AlertController.NewAlert request) {
        if (alerts.countByUserId(userId) >= MAX_ALERTS_PER_USER) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You can have up to " + MAX_ALERTS_PER_USER + " alerts.");
        }
        followed.requireAvailable(request.symbol());
        if (request.notifySms() && users.findById(userId).map(u -> u.getPhone() == null).orElse(true)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Add a phone number before asking for text messages.");
        }

        PriceAlert alert = new PriceAlert();
        alert.userId = userId;
        alert.symbol = request.symbol();
        alert.notifyEmail = request.notifyEmail();
        alert.notifySms = request.notifySms();
        OptionalLong last = prices.lastPrice(request.symbol());

        if (request.percentMove() != null) {
            // A percent move becomes a fixed price here, so the evaluator only ever compares prices.
            long reference = last.orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                    "No trade in " + request.symbol() + " yet to measure the move from. Set a price instead, or try again shortly."));
            alert.percentMove = request.percentMove();
            alert.referencePrice = reference;
            alert.direction = request.percentMove().signum() > 0 ? Direction.ABOVE : Direction.BELOW;
            alert.threshold = BigDecimal.valueOf(reference)
                    .multiply(HUNDRED.add(request.percentMove())).divide(HUNDRED, 0, RoundingMode.HALF_EVEN).longValueExact();
            alert.armed = alert.threshold != reference;
        } else {
            alert.direction = request.direction();
            alert.threshold = Price.fromDecimal(request.price());
            // Already past the threshold: there is nothing to cross yet, so wait for the price to come back first.
            alert.armed = last.isEmpty() || (alert.direction == Direction.ABOVE
                    ? last.getAsLong() < alert.threshold : last.getAsLong() > alert.threshold);
        }
        if (alert.threshold <= 0) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "The alert price must be above zero.");
        }
        BigDecimal rearm = request.rearmPercent() == null ? DEFAULT_REARM_PERCENT : request.rearmPercent();
        alert.band = Math.max(ONE_CENT, BigDecimal.valueOf(alert.threshold)
                .multiply(rearm).divide(HUNDRED, 0, RoundingMode.HALF_EVEN).longValueExact());

        alerts.saveAndFlush(alert);
        events.publishEvent(new AlertChange.Created(alert.toEngine()));
        return alert;
    }

    @Transactional
    void delete(long userId, long alertId) {
        if (alerts.deleteByIdAndUserId(alertId, userId) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such alert.");
        }
        events.publishEvent(new AlertChange.Deleted(alertId));
    }
}
