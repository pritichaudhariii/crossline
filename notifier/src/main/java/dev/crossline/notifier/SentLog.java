package dev.crossline.notifier;

/**
 * Remembers which messages went out. SQS can deliver an event twice, and one channel can fail after
 * the other has succeeded, so a delivery is claimed per event and channel before it is sent.
 */
interface SentLog {
    enum Claim {
        /** Nobody has sent this yet: go ahead. */
        GRANTED,
        ALREADY_SENT,
        /** Another invocation is sending it right now, or died while doing so. Try again later. */
        IN_PROGRESS
    }

    Claim claim(String delivery);

    void markSent(String delivery);

    void release(String delivery);
}
