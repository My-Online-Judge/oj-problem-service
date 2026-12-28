package vn.thanhtuanle.contest;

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
import vn.thanhtuanle.contest.dto.ContestDetail;
import vn.thanhtuanle.contest.dto.ContestRequest;
import vn.thanhtuanle.contest.dto.ContestSummary;
import vn.thanhtuanle.contest.dto.InviteResult;
import vn.thanhtuanle.contest.dto.ProblemCell;
import vn.thanhtuanle.contest.dto.ScoreboardResponse;
import vn.thanhtuanle.contest.enrollment.EnrollmentService;
import vn.thanhtuanle.entity.Problem;
import vn.thanhtuanle.oj.common.identity.IdentityUnavailableException;
import vn.thanhtuanle.oj.common.identity.PublicUser;
import vn.thanhtuanle.oj.common.identity.PublicUserClient;
import vn.thanhtuanle.oj.common.web.error.AppException;
import vn.thanhtuanle.oj.common.web.error.RateLimitedException;
import vn.thanhtuanle.oj.common.web.error.ResourceNotFoundException;
import vn.thanhtuanle.problem.ProblemRepository;
import vn.thanhtuanle.problem.ProblemService;
import vn.thanhtuanle.problem.dto.ProblemResponseDto;
import vn.thanhtuanle.support.MutableClock;
import vn.thanhtuanle.support.PostgresTest;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.when;

/**
 * Private contests and the scoreboard freeze over real Postgres. Not transactional: a wrong password must stay counted
 * after its request is refused, which a surrounding transaction would hide. Each test removes what it wrote.
 */
class ContestToolsTest extends PostgresTest {

    /** Every contest here runs from T to T + 3h; a frozen one freezes at T + 2h. */
    private static final Instant T = Instant.parse("2026-10-21T02:00:00Z");
    private static final Instant END = T.plus(Duration.ofHours(3));
    private static final Instant FREEZE = T.plus(Duration.ofHours(2));
    private static final String PASSWORD = "open sesame";

    @TestConfiguration
    static class Clocks {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(T);
        }
    }

    @Autowired ContestService contests;
    @Autowired EnrollmentService enrollments;
    @Autowired ScoreboardService scoreboards;
    @Autowired ProblemService problemService;
    @Autowired ProblemRepository problems;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;
    @MockitoBean PublicUserClient users;

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private final List<UUID> submissions = new ArrayList<>();
    private String problem;
    private String slug;

    @BeforeEach
    void beforeTheStart() {
        clock.set(T.minus(Duration.ofHours(1)));
        problem = "tools-p-" + UUID.randomUUID();
        problems.saveAndFlush(Problem.builder().title("Sum").problemSlug(problem)
                .status(ProblemStatus.ACTIVE.getValue()).timeLimit(1000).memoryLimit(256L).build());
        slug = "c-tools-" + UUID.randomUUID().toString().substring(0, 8);
        when(users.byUsername("alice")).thenReturn(Optional.of(new PublicUser(alice, "alice", "Alice", null, null)));
        when(users.byUsername("bob")).thenReturn(Optional.of(new PublicUser(bob, "bob", "Bob", null, null)));
        when(users.byUsername("nobody")).thenReturn(Optional.empty());
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM t_contests WHERE slug = ?", slug);
        submissions.forEach(id -> jdbc.update("DELETE FROM t_processed_verdicts WHERE submission_id = ?", id));
        jdbc.update("DELETE FROM t_problem_stats WHERE problem_id = ?", problemId());
        jdbc.update("DELETE FROM t_problems WHERE problem_slug = ?", problem);
    }

    private UUID problemId() {
        return jdbc.queryForObject("SELECT id FROM t_problems WHERE problem_slug = ?", UUID.class, problem);
    }

    private ContestRequest request(ContestEnrollment kind, String password, Integer freezeMinutes, Instant endsAt) {
        return new ContestRequest(slug, "Cup", "Secret notes", T, endsAt, ContestStatus.PUBLISHED, List.of(problem),
                kind, password, freezeMinutes);
    }

    private void create(ContestEnrollment kind, String password, Integer freezeMinutes) {
        contests.create(request(kind, password, freezeMinutes, END), true);
    }

    private static ErrorCode codeOf(Throwable e) {
        assertThat(e).isInstanceOf(AppException.class);
        return (ErrorCode) ((AppException) e).getErrorCode();
    }

    private ErrorCode refusal(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        return codeOf(catchThrowable(call));
    }

    private List<String> listedFor(UUID viewer, boolean editor) {
        return contests.list(editor, Optional.ofNullable(viewer)).upcoming().stream().map(ContestSummary::slug)
                .filter(slug::equals).toList();
    }

    /** A judged submission, as the verdict consumer leaves it. */
    private void verdict(UUID user, int status, Instant submittedAt) {
        UUID id = UUID.randomUUID();
        submissions.add(id);
        UUID contestId = jdbc.queryForObject("SELECT id FROM t_contests WHERE slug = ?", UUID.class, slug);
        jdbc.update("""
                INSERT INTO t_processed_verdicts (submission_id, processed_at, last_status, contest_id, user_id, problem_id, submitted_at)
                VALUES (?, now(), ?, ?, ?, ?, ?)""", id, status, contestId, user, problemId(),
                submittedAt.atOffset(ZoneOffset.UTC));
        jdbc.update("""
                INSERT INTO t_problem_stats (problem_id, verdict, submission_count) VALUES (?, ?, 1)
                ON CONFLICT (problem_id, verdict) DO UPDATE SET submission_count = t_problem_stats.submission_count + 1""",
                problemId(), status);
        new ContestScoreRepository(new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc))
                .recompute(contestId, user, problemId());
    }

    private Map<UUID, ProblemCell> cells(boolean editor) {
        ScoreboardResponse board = scoreboards.scoreboard(slug, editor, Optional.empty());
        return board.rows().stream().collect(java.util.stream.Collectors.toMap(r -> r.user().id(),
                r -> r.problems().get("A")));
    }

    // ---- private contests ----

    @Test
    void aPasswordContestShowsStrangersItsTitleOnly() {
        create(ContestEnrollment.PASSWORD, PASSWORD, null);

        assertThat(listedFor(null, false)).containsExactly(slug);
        for (Instant now : List.of(T.plusSeconds(60), END)) { // while it runs, and after: it never becomes an archive
            clock.set(now);
            ContestDetail seen = contests.detail(slug, false, false, Optional.of(bob));
            assertThat(seen.title()).isEqualTo("Cup");
            assertThat(seen.membersOnly()).isTrue();
            assertThat(seen.description()).isNull();
            assertThat(seen.problems()).isEmpty();
            assertThat(refusal(() -> scoreboards.scoreboard(slug, false, Optional.of(bob))))
                    .isEqualTo(ErrorCode.CONTEST_MEMBERS_ONLY);
            assertThatThrownBy(() -> contests.problem(slug, "A", false, Optional.of(bob)))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }

    @Test
    void theRightPasswordLetsAUserInForGood() {
        create(ContestEnrollment.PASSWORD, PASSWORD, null);

        assertThat(refusal(() -> enrollments.enroll(slug, alice, false, null))).isEqualTo(ErrorCode.CONTEST_PASSWORD_WRONG);
        assertThat(refusal(() -> enrollments.enroll(slug, alice, false, "wrong"))).isEqualTo(ErrorCode.CONTEST_PASSWORD_WRONG);
        assertThat(enrollments.enroll(slug, alice, false, PASSWORD).enrolled()).isTrue();
        assertThat(enrollments.enroll(slug, alice, false, "wrong").enrolled()).as("registered already").isTrue();

        clock.set(END);
        ContestDetail seen = contests.detail(slug, false, false, Optional.of(alice));
        assertThat(seen.membersOnly()).isFalse();
        assertThat(seen.description()).isEqualTo("Secret notes");
        assertThat(seen.problems()).hasSize(1);
        assertThat(contests.problem(slug, "A", false, Optional.of(alice)).getTitle()).isEqualTo("Sum");
        assertThat(scoreboards.scoreboard(slug, false, Optional.of(alice)).rows()).hasSize(1);
    }

    @Test
    void theEleventhWrongPasswordWaitsForTheWindow() {
        create(ContestEnrollment.PASSWORD, PASSWORD, null);
        // Together, as a script would send them: each is counted before it is compared.
        List<ErrorCode> refusals = IntStream.range(0, 12)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> refusal(() -> enrollments.enroll(slug, bob, false, "guess" + i))))
                .toList().stream().map(CompletableFuture::join).toList();

        assertThat(refusals).filteredOn(ErrorCode.CONTEST_PASSWORD_WRONG::equals).hasSize(10);
        assertThat(refusals).filteredOn(ErrorCode.CONTEST_PASSWORD_LOCKED::equals).hasSize(2);
        Throwable locked = catchThrowable(() -> enrollments.enroll(slug, bob, false, PASSWORD));
        assertThat(codeOf(locked)).as("even the right one").isEqualTo(ErrorCode.CONTEST_PASSWORD_LOCKED);
        assertThat(((RateLimitedException) locked).getRetryAfterSeconds()).isEqualTo(900);
        assertThat(enrollments.enroll(slug, alice, false, PASSWORD).enrolled()).as("another user").isTrue();

        clock.set(T.minus(Duration.ofMinutes(45)));
        assertThat(enrollments.enroll(slug, bob, false, PASSWORD).enrolled()).isTrue();
    }

    @Test
    void aPasswordContestAlwaysHasAPassword() {
        assertThatThrownBy(() -> create(ContestEnrollment.PASSWORD, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Enter a password for this contest");
        create(ContestEnrollment.PASSWORD, PASSWORD, null);

        contests.update(slug, request(ContestEnrollment.PASSWORD, null, null, END), true); // left out: it stays
        assertThat(enrollments.enroll(slug, alice, false, PASSWORD).enrolled()).isTrue();

        String stored = jdbc.queryForObject("SELECT password_hash FROM t_contests WHERE slug = ?", String.class, slug);
        assertThat(stored).startsWith("$2a$").doesNotContain(PASSWORD);
        assertThat(request(ContestEnrollment.PASSWORD, PASSWORD, null, END).toString()).doesNotContain(PASSWORD);

        contests.update(slug, request(ContestEnrollment.OPEN, null, null, END), true);
        assertThat(jdbc.queryForObject("SELECT password_hash FROM t_contests WHERE slug = ?", String.class, slug)).isNull();
    }

    @Test
    void anInviteContestDoesNotExistForStrangers() {
        create(ContestEnrollment.INVITE, null, null);

        assertThat(listedFor(null, false)).isEmpty();
        assertThat(listedFor(bob, false)).isEmpty();
        assertThatThrownBy(() -> contests.detail(slug, false, false, Optional.of(bob))).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> scoreboards.scoreboard(slug, false, Optional.of(bob))).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> enrollments.enroll(slug, bob, false)).isInstanceOf(ResourceNotFoundException.class);

        assertThat(enrollments.invite(slug, List.of("alice", "alice"))).isEqualTo(new InviteResult(1, 0));
        assertThat(enrollments.invite(slug, List.of("alice", "bob"))).isEqualTo(new InviteResult(1, 1));
        assertThat(listedFor(bob, false)).containsExactly(slug);
        assertThat(listedFor(null, true)).containsExactly(slug);
        assertThat(refusal(() -> enrollments.withdraw(slug, bob, false))).isEqualTo(ErrorCode.ENROLLMENT_BY_INVITATION);

        clock.set(T.plusSeconds(60));
        assertThat(contests.problem(slug, "A", false, Optional.of(bob)).getTitle()).isEqualTo("Sum");
        enrollments.remove(slug, bob);
        assertThatThrownBy(() -> contests.problem(slug, "A", false, Optional.of(bob))).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void anInviteWithAnUnknownNameAddsNobody() {
        create(ContestEnrollment.INVITE, null, null);

        assertThatThrownBy(() -> enrollments.invite(slug, List.of("alice", "nobody")))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("Unknown username: nobody");
        when(users.byUsername("carol")).thenThrow(new IdentityUnavailableException("down", null));
        assertThat(refusal(() -> enrollments.invite(slug, List.of("alice", "carol")))).isEqualTo(ErrorCode.IDENTITY_UNAVAILABLE);
        assertThat(listedFor(alice, false)).isEmpty();
    }

    // ---- the freeze ----

    @Test
    void contestantsSeeTheBoardAsItStoodAtTheFreeze() {
        create(ContestEnrollment.OPEN, null, 60);
        verdict(alice, 1, FREEZE.minusSeconds(60));
        verdict(alice, 0, FREEZE.minusMillis(1));  // the last instant before
        verdict(alice, -1, FREEZE.plusSeconds(5)); // solved before the freeze: nothing is pending
        verdict(bob, -1, FREEZE.minusSeconds(30));
        clock.set(FREEZE.minusSeconds(1));
        assertThat(cells(false)).isEqualTo(cells(true));

        verdict(bob, 0, FREEZE);                   // the freeze's own instant is hidden
        clock.set(FREEZE);
        assertThat(cells(false)).isEqualTo(Map.of(
                alice, new ProblemCell(true, 2, 119L), bob, new ProblemCell(false, 1, null, 1)));
        assertThat(cells(true).get(bob)).isEqualTo(new ProblemCell(true, 2, 120L));
        assertThat(scoreboards.scoreboard(slug, false, Optional.empty()).frozen()).isTrue();
        assertThat(contests.detail(slug, false, false, Optional.of(bob)).myProgress().get("A").solved())
                .as("one's own result shows").isTrue();

        clock.set(END.plusSeconds(1));
        assertThat(cells(false).get(bob).solved()).as("still frozen after the end").isFalse();
        contests.unfreeze(slug);
        contests.unfreeze(slug);
        assertThat(cells(false)).isEqualTo(cells(true));
        assertThat(scoreboards.scoreboard(slug, false, Optional.empty()).frozen()).isFalse();
    }

    @Test
    void theProblemsPublicStatisticsLeaveOutWhatIsFrozen() {
        create(ContestEnrollment.OPEN, null, 60);
        verdict(alice, 1, FREEZE.minusSeconds(60));
        verdict(bob, 0, FREEZE.plusSeconds(60));
        clock.set(FREEZE.plusSeconds(90));

        ProblemResponseDto frozen = problemService.getProblemBySlug(problem, false);
        assertThat(frozen.getStatisticInfo()).containsEntry("0", 0).containsEntry("1", 1);
        assertThat(contests.frozenIds()).hasSize(1);

        clock.set(END);
        contests.unfreeze(slug);
        assertThat(problemService.getProblemBySlug(problem, false).getStatisticInfo()).containsEntry("0", 1);
        assertThat(contests.frozenIds()).isEmpty();
    }

    @Test
    void theFreezeFollowsTheEndUntilItBegins() {
        create(ContestEnrollment.OPEN, null, 60);
        Instant later = END.plus(Duration.ofMinutes(30));
        clock.set(T.plusSeconds(60));
        assertThat(contests.update(slug, request(ContestEnrollment.OPEN, null, null, later), true).freezeAt())
                .isEqualTo(later.minus(Duration.ofHours(1)));
        assertThat(contests.update(slug, request(ContestEnrollment.OPEN, null, 0, END), true).freezeAt()).isNull();
        assertThat(contests.update(slug, request(ContestEnrollment.OPEN, null, 60, END), true).freezeAt()).isEqualTo(FREEZE);

        clock.set(FREEZE);
        assertThat(contests.update(slug, request(ContestEnrollment.OPEN, null, null, later), true).freezeAt())
                .as("a later end reveals nothing").isEqualTo(FREEZE);
        assertThat(refusal(() -> contests.update(slug, request(ContestEnrollment.OPEN, null, 0, later), true)))
                .isEqualTo(ErrorCode.CONTEST_FREEZE_LOCKED);
        assertThat(refusal(() -> contests.unfreeze(slug))).isEqualTo(ErrorCode.CONTEST_NOT_ENDED);
    }

    @Test
    void aFreezeThatFitsNoContestIsRefused() {
        assertThatThrownBy(() -> create(ContestEnrollment.OPEN, null, 181)).isInstanceOf(IllegalArgumentException.class);
        create(ContestEnrollment.OPEN, null, null);
        clock.set(END);
        assertThat(refusal(() -> contests.unfreeze(slug))).isEqualTo(ErrorCode.CONTEST_NOT_FROZEN);
        assertThat(refusal(() -> contests.update(slug, request(ContestEnrollment.OPEN, null, 60, END), true)))
                .as("everyone has seen this board").isEqualTo(ErrorCode.CONTEST_FREEZE_LOCKED);
    }
}
