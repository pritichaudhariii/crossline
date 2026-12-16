package dev.crossline.alerts;

import dev.crossline.engine.Alert;
import dev.crossline.engine.Direction;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;

/** An alert as stored. After creation only the evaluation side changes it, through TransitionStore. */
@Entity
@Table(name = "alert")
class PriceAlert {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    long userId;
    String symbol;
    @Enumerated(EnumType.STRING)
    Direction direction;
    long threshold;
    long band;
    @Column(precision = 7, scale = 3)
    BigDecimal percentMove;
    Long referencePrice;
    boolean notifyEmail;
    boolean notifySms;
    @Column(updatable = false)
    boolean armed;
    @Column(updatable = false)
    int firings;
    @Column(insertable = false, updatable = false)
    Instant lastFiredAt;
    @Column(updatable = false)
    Instant createdAt = Instant.now();

    Alert toEngine() {
        return new Alert(id, symbol, direction, threshold, band, armed, firings);
    }
}
