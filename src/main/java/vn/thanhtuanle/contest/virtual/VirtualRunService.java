package vn.thanhtuanle.contest.virtual;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.thanhtuanle.common.exception.ErrorCode;
import vn.thanhtuanle.contest.Contest;
import vn.thanhtuanle.contest.ContestPhase;
import vn.thanhtuanle.contest.ContestRepository;
import vn.thanhtuanle.contest.ContestStatus;
import vn.thanhtuanle.contest.enrollment.EnrollmentService;
import vn.thanhtuanle.oj.common.web.error.AppException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

/**
 * Virtual contests: a user takes a finished contest against their own clock. The submissions are practice (they carry no
 * contest), so nothing official changes; the run only lets them in and says which of them score.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class VirtualRunService {

    private final VirtualRunRepository runs;
    private final ContestRepository contests;
    private final EnrollmentService access;
    private final Clock clock;

    /**
     * Starts the caller's run, or answers the one still going. Only once the contest is over for everyone: a frozen
     * board still hides results that the virtual standings would show.
     */
    @Transactional
    public VirtualRun start(String slug, UUID userId, boolean editor) {
        Contest contest = access.requireAccess(slug, editor, Optional.of(userId));
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        if (!isOpen(contest, now)) {
            throw new AppException(ErrorCode.VIRTUAL_CONTEST_CLOSED);
        }
        if (!access.maySeeProblems(contest, Optional.of(userId), false)) {
            throw new AppException(ErrorCode.CONTEST_MEMBERS_ONLY); // an editor too: takes() lets in members only
        }
        Duration length = Duration.between(contest.getStartsAt(), contest.getEndsAt());
        runs.start(contest.getId(), userId, new VirtualRun(now, now.plus(length)));
        log.info("User {} takes contest {} as a virtual contest", userId, slug);
        return runs.find(contest.getId(), userId).orElseThrow();
    }

    /** The user's latest run of the contest, going or finished; none while the contest itself is not over. */
    @Transactional(readOnly = true)
    public Optional<VirtualRun> of(Contest contest, Optional<UUID> user) {
        return user.filter(u -> isOpen(contest, clock.instant())).flatMap(u -> runs.find(contest.getId(), u));
    }

    /** Whether a submission naming this contest belongs to the user's virtual run of it, going on now. */
    @Transactional(readOnly = true)
    public boolean takes(String contestSlug, String problemSlug, UUID userId) {
        return contests.findBySlugContaining(contestSlug, problemSlug)
                .filter(c -> access.maySeeProblems(c, Optional.of(userId), false))
                .flatMap(c -> of(c, Optional.of(userId)))
                .filter(run -> run.isRunningAt(clock.instant()))
                .isPresent();
    }

    private static boolean isOpen(Contest contest, Instant now) {
        return contest.getStatus() == ContestStatus.PUBLISHED && !contest.isFrozenAt(now)
                && ContestPhase.of(contest.getStartsAt(), contest.getEndsAt(), now) == ContestPhase.ENDED;
    }
}
