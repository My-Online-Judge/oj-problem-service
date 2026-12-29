package vn.thanhtuanle.contest.virtual;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import vn.thanhtuanle.contest.ScoreRow;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class VirtualRunRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public Optional<VirtualRun> find(UUID contestId, UUID userId) {
        return jdbc.query("""
                SELECT started_at, ends_at FROM t_virtual_runs
                WHERE contest_id = :contestId AND user_id = :userId""",
                Map.of("contestId", contestId, "userId", userId),
                (rs, i) -> new VirtualRun(rs.getObject("started_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("ends_at", OffsetDateTime.class).toInstant())).stream().findFirst();
    }

    /**
     * Starts the run unless one is still going. One statement, so two starts that race (a double click, two tabs) leave
     * the first one's times.
     */
    public void start(UUID contestId, UUID userId, VirtualRun run) {
        jdbc.update("""
                INSERT INTO t_virtual_runs (contest_id, user_id, started_at, ends_at)
                VALUES (:contestId, :userId, :startedAt, :endsAt)
                ON CONFLICT (contest_id, user_id)
                DO UPDATE SET started_at = EXCLUDED.started_at, ends_at = EXCLUDED.ends_at
                WHERE t_virtual_runs.ends_at <= EXCLUDED.started_at""",
                Map.of("contestId", contestId, "userId", userId, "startedAt", utc(run.startedAt()),
                        "endsAt", utc(run.endsAt())));
    }

    /**
     * The user's score per problem over the practice submissions sent during the run, by the same rules as
     * {@code ContestScoreRepository}'s: compile (-2) and system errors (5) are no tries.
     */
    public List<ScoreRow> scores(UUID userId, VirtualRun run, Collection<UUID> problemIds) {
        if (problemIds.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
                WITH v AS (
                    SELECT problem_id, last_status, submitted_at,
                           min(submitted_at) FILTER (WHERE last_status = 0) OVER (PARTITION BY problem_id) AS first_ac
                    FROM t_processed_verdicts
                    WHERE user_id = :userId AND contest_id IS NULL AND problem_id IN (:problemIds)
                      AND submitted_at >= :startedAt AND submitted_at < :endsAt
                )
                SELECT problem_id, first_ac,
                       count(*) FILTER (WHERE last_status NOT IN (0, -2, 5)
                                        AND (first_ac IS NULL OR submitted_at < first_ac)) AS tries
                FROM v GROUP BY problem_id, first_ac""",
                Map.of("userId", userId, "problemIds", problemIds, "startedAt", utc(run.startedAt()),
                        "endsAt", utc(run.endsAt())),
                (rs, i) -> {
                    OffsetDateTime firstAc = rs.getObject("first_ac", OffsetDateTime.class);
                    return new ScoreRow(userId, rs.getObject("problem_id", UUID.class), rs.getInt("tries"),
                            firstAc == null ? null : firstAc.toInstant());
                });
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }
}
