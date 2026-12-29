package vn.thanhtuanle.contest.virtual;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import vn.thanhtuanle.common.enums.ProblemStatus;
import vn.thanhtuanle.common.exception.ErrorCode;
import vn.thanhtuanle.contest.ContestEnrollment;
import vn.thanhtuanle.contest.ContestService;
import vn.thanhtuanle.contest.ContestStatus;
import vn.thanhtuanle.contest.ScoreboardService;
import vn.thanhtuanle.contest.dto.ContestRequest;
import vn.thanhtuanle.contest.dto.ProblemCell;
import vn.thanhtuanle.contest.dto.ScoreboardRow;
import vn.thanhtuanle.contest.enrollment.EnrollmentService;
import vn.thanhtuanle.entity.Problem;
import vn.thanhtuanle.oj.common.event.SubmissionVerdictRecorded;
import vn.thanhtuanle.oj.common.identity.PublicUserClient;
import vn.thanhtuanle.oj.common.web.error.AppException;
import vn.thanhtuanle.oj.common.web.error.ResourceNotFoundException;
import vn.thanhtuanle.problem.ProblemRepository;
import vn.thanhtuanle.problem.ProblemStatsRecorder;
import vn.thanhtuanle.support.MutableClock;
import vn.thanhtuanle.support.PostgresTest;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;

/** Virtual contests over real Postgres. Real commits (two starts race), so each test removes what it wrote. */
class VirtualContestTest extends PostgresTest {

    private static final int AC = 0;
    private static final int WA = -1;
    private static final int CE = -2;
    /** The contest runs from T to T + 3h. */
    private static final Instant T = Instant.parse("2026-10-21T02:00:00Z");
    private static final Instant END = T.plus(Duration.ofHours(3));
    /** When alice starts her virtual run. */
    private static final Instant V = END.plus(Duration.ofDays(2));

    @TestConfiguration
    static class Clocks {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(T);
        }
    }

    @Autowired VirtualRunService runs;
    @Autowired ContestService contests;
    @Autowired EnrollmentService enrollments;
    @Autowired ScoreboardService scoreboards;
    @Autowired ProblemStatsRecorder recorder;
    @Autowired ProblemRepository problems;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;
    @MockitoBean PublicUserClient users;

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final UUID carol = UUID.randomUUID();
    private String problem;
    private String slug;

    @BeforeEach
    void beforeTheStart() {
        clock.set(T.minus(Duration.ofHours(1)));
        problem = "virt-p-" + UUID.randomUUID();
        problems.saveAndFlush(Problem.builder().title("Sum").problemSlug(problem)
                .status(ProblemStatus.INACTIVE.getValue()).timeLimit(1000).memoryLimit(256L).build());
        slug = "c-virt-" + UUID.randomUUID().toString().substring(0, 8);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM t_contests WHERE slug = ?", slug);
        jdbc.update("DELETE FROM t_processed_verdicts WHERE problem_id = ?", problemId());
        jdbc.update("DELETE FROM t_problem_stats WHERE problem_id = ?", problemId());
        jdbc.update("DELETE FROM t_problems WHERE problem_slug = ?", problem);
    }

    private UUID problemId() {
        return jdbc.queryForObject("SELECT id FROM t_problems WHERE problem_slug = ?", UUID.class, problem);
    }

    private UUID contestId() {
        return jdbc.queryForObject("SELECT id FROM t_contests WHERE slug = ?", UUID.class, slug);
    }

    private void create(ContestEnrollment kind, String password, Integer freezeMinutes) {
        contests.create(new ContestRequest(slug, "Cup", null, T, END, ContestStatus.PUBLISHED, List.of(problem), kind,
                password, freezeMinutes), true);
    }

    private UUID verdict(UUID user, int verdict, UUID contest, Instant at) {
        UUID id = UUID.randomUUID();
        recorder.record(new SubmissionVerdictRecorded(id, problemId(), verdict, false, user, contest, at));
        return id;
    }

    private static Instant minute(Instant from, int minutes) {
        return from.plus(Duration.ofMinutes(minutes));
    }

    private ErrorCode refusal(UUID user, boolean editor) {
        Throwable e = catchThrowable(() -> runs.start(slug, user, editor));
        assertThat(e).isInstanceOf(AppException.class);
        return (ErrorCode) ((AppException) e).getErrorCode();
    }

    private List<ScoreboardRow> virtualBoard(UUID user) {
        return scoreboards.virtualScoreboard(slug, false, user).rows();
    }

    @Test
    void itStartsOnlyOnceTheContestIsOverAndRevealed() {
        create(ContestEnrollment.OPEN, null, 60);

        clock.set(END.minusSeconds(1));
        assertThat(refusal(alice, true)).isEqualTo(ErrorCode.VIRTUAL_CONTEST_CLOSED);
        clock.set(END); // over, still frozen
        assertThat(refusal(alice, false)).isEqualTo(ErrorCode.VIRTUAL_CONTEST_CLOSED);
        contests.unfreeze(slug);
        assertThat(runs.start(slug, alice, false)).isEqualTo(new VirtualRun(END, END.plus(Duration.ofHours(3))));
    }

    @Test
    void aDraftIsNotFoundAndAPrivateContestTakesItsMembersOnly() {
        create(ContestEnrollment.PASSWORD, "open sesame", null);
        clock.set(T);
        enrollments.enroll(slug, alice, false, "open sesame");
        clock.set(V);

        assertThat(refusal(bob, false)).isEqualTo(ErrorCode.CONTEST_MEMBERS_ONLY);
        assertThat(refusal(bob, true)).isEqualTo(ErrorCode.CONTEST_MEMBERS_ONLY);
        runs.start(slug, alice, false);
        assertThat(runs.takes(slug, problem, alice)).isTrue();
        enrollments.remove(slug, alice);
        assertThat(runs.takes(slug, problem, alice)).isFalse();

        jdbc.update("UPDATE t_contests SET status = 'DRAFT' WHERE slug = ?", slug);
        assertThatThrownBy(() -> runs.start(slug, alice, false)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(refusal(alice, true)).isEqualTo(ErrorCode.VIRTUAL_CONTEST_CLOSED);
    }

    @Test
    void startsThatRaceLeaveOneRunAndANewOneReplacesItOnceItIsOver() {
        create(ContestEnrollment.OPEN, null, null);
        clock.set(V);
        List<CompletableFuture<VirtualRun>> starts = IntStream.range(0, 4)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> runs.start(slug, alice, false))).toList();
        assertThat(starts).allSatisfy(s -> assertThat(s.join().startedAt()).isEqualTo(V));

        clock.set(minute(V, 90));
        assertThat(runs.start(slug, alice, false).startedAt()).isEqualTo(V);
        clock.set(minute(V, 180));
        assertThat(runs.start(slug, alice, false).startedAt()).isEqualTo(minute(V, 180));
        assertThat(contests.detail(slug, false, false, Optional.of(alice)).virtualRun().startedAt())
                .isEqualTo(minute(V, 180));
        assertThat(contests.detail(slug, false, false, Optional.of(bob)).virtualRun()).isNull();
        assertThat(contests.detail(slug, false, false, Optional.empty()).virtualRun()).isNull();
    }

    @Test
    void itTakesSubmissionsOfItsOwnUserUntilItEnds() {
        create(ContestEnrollment.OPEN, null, null);
        clock.set(V);
        runs.start(slug, alice, false);

        assertThat(runs.takes(slug, problem, alice)).isTrue();
        assertThat(runs.takes(slug, problem, bob)).isFalse();
        assertThat(runs.takes(slug, "another-problem", alice)).isFalse();
        assertThat(runs.takes("another-contest", problem, alice)).isFalse();
        clock.set(minute(V, 180).minusSeconds(1));
        assertThat(runs.takes(slug, problem, alice)).isTrue();
        clock.set(minute(V, 180));
        assertThat(runs.takes(slug, problem, alice)).isFalse();
    }

    @Test
    void itsStandingsAreTheBoardAtTheSameMinuteWithTheRunOnIt() {
        create(ContestEnrollment.OPEN, null, null);
        clock.set(T);
        verdict(bob, AC, contestId(), minute(T, 30));
        verdict(carol, WA, contestId(), minute(T, 10));
        verdict(carol, AC, contestId(), minute(T, 100));
        clock.set(V);
        runs.start(slug, alice, false);
        verdict(alice, AC, null, V.minusSeconds(1));    // before the run
        verdict(alice, CE, null, minute(V, 1));         // no try
        verdict(alice, WA, null, minute(V, 2));
        UUID accepted = verdict(alice, AC, null, minute(V, 20));

        clock.set(minute(V, 40));
        assertThat(virtualBoard(alice)).extracting(r -> r.rank(), r -> r.user().id(), r -> r.virtual(), r -> r.problems().get("A"))
                .containsExactly(tuple(1, bob, false, new ProblemCell(true, 1, 30L)),
                        tuple(2, alice, true, new ProblemCell(true, 2, 20L)),
                        tuple(2, carol, false, new ProblemCell(false, 1, null)));

        clock.set(minute(V, 200)); // over: the final board, and a late submission of hers does not count
        verdict(alice, AC, null, minute(V, 180));
        assertThat(virtualBoard(alice)).extracting(r -> r.rank(), r -> r.user().id(), r -> r.solved())
                .containsExactly(tuple(1, bob, 1), tuple(2, alice, 1), tuple(2, carol, 1));

        // Judged again after the end: its submit time still decides.
        recorder.record(new SubmissionVerdictRecorded(accepted, problemId(), WA, true, alice, null, minute(V, 20)));
        assertThat(virtualBoard(alice)).extracting(r -> r.user().id()).containsExactly(bob, carol, alice);
    }

    @Test
    void nobodyElseSeesItAndNothingOfficialChanges() {
        create(ContestEnrollment.OPEN, null, null);
        clock.set(T);
        verdict(bob, AC, contestId(), minute(T, 30));
        clock.set(V);
        List<ScoreboardRow> before = scoreboards.scoreboard(slug, true, Optional.of(alice)).rows();
        runs.start(slug, alice, false);
        verdict(alice, AC, null, minute(V, 5));
        clock.set(minute(V, 40));

        for (Optional<UUID> viewer : List.of(Optional.<UUID>empty(), Optional.of(bob), Optional.of(alice))) {
            assertThat(scoreboards.scoreboard(slug, true, viewer).rows()).isEqualTo(before);
        }
        assertThat(contests.detail(slug, false, false, Optional.of(alice)).myProgress()).isEqualTo(Map.of());
        assertThat(catchThrowable(() -> virtualBoard(bob))).isInstanceOfSatisfying(AppException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VIRTUAL_CONTEST_NOT_STARTED));
    }

    @Test
    void aRunWithNothingJudgedYetIsListedLast() {
        create(ContestEnrollment.OPEN, null, null);
        clock.set(T);
        verdict(bob, WA, contestId(), minute(T, 1));
        clock.set(V);
        runs.start(slug, alice, false);
        clock.set(minute(V, 2));

        assertThat(virtualBoard(alice)).extracting(r -> r.user().id(), r -> r.virtual())
                .containsExactly(tuple(bob, false), tuple(alice, true));
    }
}
