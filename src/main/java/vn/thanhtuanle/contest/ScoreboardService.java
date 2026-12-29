package vn.thanhtuanle.contest;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.thanhtuanle.common.enums.ProblemStatus;
import vn.thanhtuanle.common.exception.ErrorCode;
import vn.thanhtuanle.contest.dto.ScoreboardResponse;
import vn.thanhtuanle.contest.dto.ScoreboardRow;
import vn.thanhtuanle.oj.common.identity.PublicUser;
import vn.thanhtuanle.oj.common.identity.PublicUserClient;
import vn.thanhtuanle.oj.common.web.error.AppException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import vn.thanhtuanle.contest.enrollment.EnrollmentRepository;
import vn.thanhtuanle.contest.enrollment.EnrollmentService;
import vn.thanhtuanle.contest.virtual.VirtualRun;
import vn.thanhtuanle.contest.virtual.VirtualRunRepository;
import vn.thanhtuanle.contest.virtual.VirtualRunService;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * A contest's ICPC scoreboard ({@link Scoreboard}) over its score rows (Task 12), with usernames from identity.
 * "Editor" means {@code contest:update}, as for the detail: a DRAFT is a 404 for everyone else, and a contest that has
 * not started shows them its labels but no rows. A private contest's board is for its members; a frozen one shows
 * everyone but editors the board as it stood at the freeze.
 */
@Service
@RequiredArgsConstructor
public class ScoreboardService {

    private final ContestScoreRepository scores;
    private final PublicUserClient publicUsers;
    private final EnrollmentRepository enrollments;
    private final EnrollmentService access;
    private final VirtualRunService virtualRuns;
    private final VirtualRunRepository virtualScores;
    private final PlatformTransactionManager transactionManager;
    private final Clock clock;

    /** What the database holds for one board: the contest's labels and the score rows of its current problems. */
    private record Board(Instant startsAt, List<String> labels, Map<UUID, String> labelByProblem, List<ScoreRow> rows,
            Set<UUID> enrolled, boolean frozen) {
    }

    /**
     * Not transactional: the contest and its score rows are read in one short read-only transaction, and identity is
     * asked for the usernames after it (PublicUserClient caches them for 5 minutes and answers what it can when
     * identity fails), so a slow identity never holds a database connection.
     */
    public ScoreboardResponse scoreboard(String slug, boolean editor, Optional<UUID> viewer) {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        return toResponse(readOnly.execute(tx -> read(slug, editor, viewer)));
    }

    /**
     * The official board as it stood when the contest was as old as the caller's virtual run is now (its final state
     * once the run is over), and the run's own row at the place it would take. The official ranks do not move.
     */
    public ScoreboardResponse virtualScoreboard(String slug, boolean editor, UUID userId) {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        VirtualBoard board = readOnly.execute(tx -> readVirtual(slug, editor, userId));
        ScoreboardResponse official = toResponse(board.official());
        ScoreboardRow own = Scoreboard.rank(board.run().startedAt(), board.official().labelByProblem(), board.scores(),
                publicUsers.byIds(Set.of(userId)), Set.of(userId)).get(0);
        return new ScoreboardResponse(official.labels(), Scoreboard.withVirtual(official.rows(), own), false);
    }

    private record VirtualBoard(Board official, VirtualRun run, List<ScoreRow> scores) {
    }

    private VirtualBoard readVirtual(String slug, boolean editor, UUID userId) {
        Contest contest = access.requireAccess(slug, editor, Optional.of(userId));
        VirtualRun run = virtualRuns.of(contest, Optional.of(userId))
                .orElseThrow(() -> new AppException(ErrorCode.VIRTUAL_CONTEST_NOT_STARTED));
        Board board = read(slug, editor, Optional.of(userId));
        Instant now = clock.instant();
        if (run.isRunningAt(now)) {
            Instant sameMoment = contest.getStartsAt().plus(Duration.between(run.startedAt(), now));
            List<ScoreRow> then = scores.findAtFreeze(contest.getId(), contest.getStartsAt(), sameMoment).stream()
                    .filter(r -> board.labelByProblem().containsKey(r.problemId()))
                    // Tries after that moment have not happened yet: not pending, absent.
                    .map(r -> new ScoreRow(r.userId(), r.problemId(), r.attemptsBeforeAc(), r.acceptedAt()))
                    .toList();
            return new VirtualBoard(new Board(board.startsAt(), board.labels(), board.labelByProblem(), then,
                    board.enrolled(), false), run, virtualScores.scores(userId, run, board.labelByProblem().keySet()));
        }
        return new VirtualBoard(board, run, virtualScores.scores(userId, run, board.labelByProblem().keySet()));
    }

    private ScoreboardResponse toResponse(Board board) {
        // Only the contestants the board lists (Task 13 review M1): one with only compile or system errors is not.
        Set<UUID> userIds = board.rows().stream().filter(Scoreboard::counts).map(ScoreRow::userId)
                .collect(Collectors.toCollection(HashSet::new));
        userIds.addAll(board.enrolled());   // a REQUIRED contest's registered users, with or without a row
        if (userIds.isEmpty()) {
            return new ScoreboardResponse(board.labels(), List.of(), board.frozen());
        }
        Map<UUID, PublicUser> users = publicUsers.byIds(userIds);
        return new ScoreboardResponse(board.labels(),
                Scoreboard.rank(board.startsAt(), board.labelByProblem(), board.rows(), users, board.enrolled()),
                board.frozen());
    }

    /**
     * Labels and problems come from the contest's current problems: score rows of a problem removed while the contest
     * was a DRAFT stay in the table and are dropped here. So are a problem soft-deleted after it was attached and its
     * rows, for everyone, editors included, as the public detail and the list count leave it out: one board, the same
     * ranking for every viewer.
     */
    private Board read(String slug, boolean editor, Optional<UUID> viewer) {
        Contest contest = access.requireAccess(slug, editor, viewer);
        List<String> labels = new ArrayList<>();
        Map<UUID, String> labelByProblem = new HashMap<>();
        contest.getProblems().stream()
                .filter(cp -> cp.getProblem().getStatus() != ProblemStatus.DELETED.getValue())
                .sorted(Comparator.comparingInt(ContestProblem::getPosition))
                .forEach(cp -> {
                    labels.add(String.valueOf(cp.getLabel()));
                    labelByProblem.put(cp.getProblem().getId(), String.valueOf(cp.getLabel()));
                });
        Instant now = clock.instant();
        boolean frozen = contest.isFrozenAt(now);
        boolean upcoming = ContestPhase.of(contest.getStartsAt(), contest.getEndsAt(), now)
                == ContestPhase.UPCOMING;
        List<ScoreRow> rows = upcoming && !editor ? List.of()
                : scoreRows(contest, frozen && !editor).stream()
                        .filter(r -> labelByProblem.containsKey(r.problemId()))
                        .toList();
        // Registered users show from the start too (editors see them before it), zero rows included (design §4.2).
        Set<UUID> enrolled = contest.getEnrollment().needsRegistration() && !(upcoming && !editor)
                ? enrollments.userIdsOf(contest.getId()) : Set.of();
        return new Board(contest.getStartsAt(), labels, labelByProblem, rows, enrolled, frozen);
    }

    private List<ScoreRow> scoreRows(Contest contest, boolean atFreeze) {
        return atFreeze ? scores.findAtFreeze(contest.getId(), contest.getStartsAt(), contest.getFreezeAt())
                : scores.findByContestId(contest.getId());
    }
}
