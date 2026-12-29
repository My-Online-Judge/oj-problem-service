package vn.thanhtuanle.contest.virtual;

import java.time.Instant;

/** A user's own run of a finished contest: it takes submissions from {@code startedAt} until before {@code endsAt}. */
public record VirtualRun(Instant startedAt, Instant endsAt) {

    public boolean isRunningAt(Instant now) {
        return !now.isBefore(startedAt) && now.isBefore(endsAt);
    }
}
