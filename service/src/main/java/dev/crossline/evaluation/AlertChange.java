package dev.crossline.evaluation;

import dev.crossline.engine.Alert;

/** Published inside the transaction that changes an alert; acted on once it has committed. */
public sealed interface AlertChange {
    record Created(Alert alert) implements AlertChange {}

    record Deleted(long alertId) implements AlertChange {}
}
