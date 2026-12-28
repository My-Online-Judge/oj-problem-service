package vn.thanhtuanle.contest;

import java.time.Instant;
import java.util.UUID;

/**
 * One user's score on one contest problem: the wrong tries before the first accepted one, and when that came (or null).
 * {@code pending} counts the tries a frozen scoreboard keeps back: made after the freeze, not solved before it.
 */
public record ScoreRow(UUID userId, UUID problemId, int attemptsBeforeAc, Instant acceptedAt, int pending) {

    public ScoreRow(UUID userId, UUID problemId, int attemptsBeforeAc, Instant acceptedAt) {
        this(userId, problemId, attemptsBeforeAc, acceptedAt, 0);
    }
}
