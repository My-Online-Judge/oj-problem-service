package vn.thanhtuanle.contest.enrollment;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import vn.thanhtuanle.common.exception.ErrorCode;
import vn.thanhtuanle.contest.Contest;
import vn.thanhtuanle.oj.common.web.error.AppException;
import vn.thanhtuanle.oj.common.web.error.RateLimitedException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

/** The password of a PASSWORD contest: hashed, and guessed at most 10 times in 15 minutes by one user. */
@Component
@RequiredArgsConstructor
public class ContestPasswords {

    static final int MAX_TRIES = 10;
    static final Duration WINDOW = Duration.ofMinutes(15);
    private static final PasswordEncoder ENCODER = new BCryptPasswordEncoder();

    private record Tries(Instant windowStart, int count) {
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;

    public static String hash(String password) {
        return ENCODER.encode(password);
    }

    /**
     * Counts the try before comparing, on a row that stays locked until the caller's transaction ends: tries sent
     * together cannot pass the limit. The caller must commit when this throws. A right password clears the count.
     */
    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = AppException.class)
    public void check(Contest contest, UUID userId, String password) {
        if (password == null) {
            throw new AppException(ErrorCode.CONTEST_PASSWORD_WRONG);
        }
        Instant now = clock.instant();
        Tries tries = count(contest.getId(), userId, now);
        if (tries.count() > MAX_TRIES) {
            long wait = Duration.between(now, tries.windowStart().plus(WINDOW)).toSeconds();
            throw new RateLimitedException(ErrorCode.CONTEST_PASSWORD_LOCKED, Math.max(1, wait));
        }
        if (!ENCODER.matches(password, contest.getPasswordHash())) {
            throw new AppException(ErrorCode.CONTEST_PASSWORD_WRONG);
        }
        jdbc.update("DELETE FROM t_contest_password_tries WHERE contest_id = :contestId AND user_id = :userId",
                Map.of("contestId", contest.getId(), "userId", userId));
    }

    private Tries count(UUID contestId, UUID userId, Instant now) {
        return jdbc.queryForObject("""
                INSERT INTO t_contest_password_tries AS t (contest_id, user_id, window_start, tries)
                VALUES (:contestId, :userId, :now, 1)
                ON CONFLICT (contest_id, user_id) DO UPDATE SET
                    tries = CASE WHEN t.window_start <= :expired THEN 1 ELSE t.tries + 1 END,
                    window_start = CASE WHEN t.window_start <= :expired THEN :now ELSE t.window_start END
                RETURNING window_start, tries""",
                Map.of("contestId", contestId, "userId", userId, "now", now.atOffset(ZoneOffset.UTC),
                        "expired", now.minus(WINDOW).atOffset(ZoneOffset.UTC)),
                (rs, i) -> new Tries(rs.getObject("window_start", OffsetDateTime.class).toInstant(), rs.getInt("tries")));
    }
}
