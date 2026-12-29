package vn.thanhtuanle.leaderboard;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class LeaderboardRepository {

    /** {@code rank}: 1 + the number of users who solved more. */
    public record Standing(int rank, UUID userId, int solved) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    /**
     * Everyone who solved a public problem (ProblemStatus.ACTIVE = 1), each problem once, in a contest or outside one.
     * What a scoreboard frozen at {@code now} hides is left out until it is revealed.
     */
    public List<Standing> standings(Instant now) {
        return jdbc.query("""
                SELECT rank() OVER (ORDER BY solved DESC) AS place, user_id, solved
                FROM (
                    SELECT v.user_id, count(DISTINCT v.problem_id) AS solved
                    FROM t_processed_verdicts v
                    JOIN t_problems p ON p.id = v.problem_id AND p.status = 1
                    WHERE v.user_id IS NOT NULL AND v.last_status = 0
                      AND NOT EXISTS (SELECT 1 FROM t_contests c
                                      WHERE c.id = v.contest_id AND c.freeze_at <= :now AND c.unfrozen_at IS NULL
                                        AND v.submitted_at >= c.freeze_at)
                    GROUP BY v.user_id
                ) counted
                ORDER BY place, user_id""", Map.of("now", now.atOffset(ZoneOffset.UTC)),
                (rs, i) -> new Standing(rs.getInt("place"), rs.getObject("user_id", UUID.class), rs.getInt("solved")));
    }
}
