package vn.thanhtuanle.contest.message;

import vn.thanhtuanle.contest.dto.ScoreboardUser;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What a caller may read of a contest's announcements and questions, newest first. */
public record ContestMessages(List<Announcement> announcements, List<Question> questions, boolean canAsk) {

    public record Announcement(UUID id, String body, Instant createdAt) {
    }

    /** {@code askedBy} is for editors only: a published answer never tells contestants who asked. */
    public record Question(UUID id, String problemLabel, String body, Instant askedAt, String answer,
            Instant answeredAt, boolean published, boolean mine, ScoreboardUser askedBy) {
    }
}
