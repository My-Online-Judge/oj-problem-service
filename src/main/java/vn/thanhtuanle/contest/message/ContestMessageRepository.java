package vn.thanhtuanle.contest.message;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import vn.thanhtuanle.contest.message.ContestMessages.Announcement;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/** {@code t_contest_announcements} and {@code t_contest_questions}. */
@Repository
@RequiredArgsConstructor
class ContestMessageRepository {

    private static final int LIST_LIMIT = 200;

    record QuestionRow(UUID id, UUID userId, String problemLabel, String body, Instant askedAt, String answer,
            Instant answeredAt, boolean published) {
    }

    private static final RowMapper<QuestionRow> QUESTION = (rs, i) -> new QuestionRow(rs.getObject("id", UUID.class),
            rs.getObject("user_id", UUID.class), rs.getString("problem_label"), rs.getString("body"),
            instant(rs, "asked_at"), rs.getString("answer"), instant(rs, "answered_at"), rs.getBoolean("published"));

    private final NamedParameterJdbcTemplate jdbc;

    List<Announcement> announcements(UUID contestId) {
        return jdbc.query("""
                SELECT id, body, created_at FROM t_contest_announcements WHERE contest_id = :contestId
                ORDER BY created_at DESC, id LIMIT :limit""",
                new MapSqlParameterSource("contestId", contestId).addValue("limit", LIST_LIMIT),
                (rs, i) -> new Announcement(rs.getObject("id", UUID.class), rs.getString("body"),
                        instant(rs, "created_at")));
    }

    void addAnnouncement(UUID contestId, String body, Instant now, UUID by) {
        jdbc.update("""
                INSERT INTO t_contest_announcements (id, contest_id, body, created_at, created_by)
                VALUES (:id, :contestId, :body, :now, :by)""",
                new MapSqlParameterSource("id", UUID.randomUUID()).addValue("contestId", contestId)
                        .addValue("body", body).addValue("now", now.atOffset(ZoneOffset.UTC)).addValue("by", by));
    }

    int deleteAnnouncement(UUID contestId, UUID id) {
        return jdbc.update("DELETE FROM t_contest_announcements WHERE id = :id AND contest_id = :contestId",
                new MapSqlParameterSource("id", id).addValue("contestId", contestId));
    }

    /** For editors: every question, the unanswered ones first. */
    List<QuestionRow> everyQuestion(UUID contestId) {
        return jdbc.query("""
                SELECT id, user_id, problem_label, body, asked_at, answer, answered_at, published
                FROM t_contest_questions WHERE contest_id = :contestId
                ORDER BY answer IS NOT NULL, asked_at DESC, id LIMIT :limit""",
                new MapSqlParameterSource("contestId", contestId).addValue("limit", LIST_LIMIT), QUESTION);
    }

    /** The viewer's own questions and the published ones. */
    List<QuestionRow> questionsFor(UUID contestId, UUID viewer) {
        return jdbc.query("""
                SELECT id, user_id, problem_label, body, asked_at, answer, answered_at, published
                FROM t_contest_questions WHERE contest_id = :contestId AND (published OR user_id = :viewer)
                ORDER BY asked_at DESC, id LIMIT :limit""",
                new MapSqlParameterSource("contestId", contestId).addValue("viewer", viewer)
                        .addValue("limit", LIST_LIMIT), QUESTION);
    }

    /**
     * Adds the question unless the user has {@code maxOpen} waiting already: 1 row, or 0. The caller holds the user's
     * lock ({@link #lockAsker}), so two questions sent together are counted one after the other.
     */
    int addQuestion(UUID contestId, UUID userId, String problemLabel, String body, Instant now, int maxOpen) {
        return jdbc.update("""
                INSERT INTO t_contest_questions (id, contest_id, user_id, problem_label, body, asked_at)
                SELECT :id, :contestId, :userId, CAST(:label AS char(1)), :body, :now
                WHERE (SELECT count(*) FROM t_contest_questions
                       WHERE contest_id = :contestId AND user_id = :userId AND answer IS NULL) < :maxOpen""",
                new MapSqlParameterSource("id", UUID.randomUUID()).addValue("contestId", contestId)
                        .addValue("userId", userId).addValue("label", problemLabel).addValue("body", body)
                        .addValue("now", now.atOffset(ZoneOffset.UTC)).addValue("maxOpen", maxOpen));
    }

    /** Until the transaction ends, one user's questions in one contest take turns. */
    void lockAsker(UUID contestId, UUID userId) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))",
                new MapSqlParameterSource("key", "question:" + contestId + ":" + userId), rs -> { });
    }

    int answer(UUID contestId, UUID id, String answer, boolean published, Instant now, UUID by) {
        return jdbc.update("""
                UPDATE t_contest_questions
                SET answer = :answer, published = :published, answered_at = :now, answered_by = :by
                WHERE id = :id AND contest_id = :contestId""",
                new MapSqlParameterSource("id", id).addValue("contestId", contestId).addValue("answer", answer)
                        .addValue("published", published).addValue("now", now.atOffset(ZoneOffset.UTC))
                        .addValue("by", by));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime time = rs.getObject(column, OffsetDateTime.class);
        return time == null ? null : time.toInstant();
    }
}
