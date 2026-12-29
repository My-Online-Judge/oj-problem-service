package vn.thanhtuanle.leaderboard;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import vn.thanhtuanle.common.enums.ProblemStatus;
import vn.thanhtuanle.entity.Problem;
import vn.thanhtuanle.oj.common.event.SubmissionVerdictRecorded;
import vn.thanhtuanle.oj.common.identity.PublicUser;
import vn.thanhtuanle.oj.common.identity.PublicUserClient;
import vn.thanhtuanle.problem.ProblemRepository;
import vn.thanhtuanle.problem.ProblemStatsRecorder;
import vn.thanhtuanle.support.MutableClock;
import vn.thanhtuanle.support.PostgresTest;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The leaderboard over real Postgres, its verdicts fed through the statistics' recorder as the consumer feeds them. */
@AutoConfigureMockMvc
@Transactional // each test rolls back: PostgresTest shares one database with ProblemSchemaTest, which expects no rows
class LeaderboardTest extends PostgresTest {

    private static final int AC = 0;
    private static final int WA = -1;
    private static final Instant T = Instant.parse("2026-10-21T02:00:00Z");

    @TestConfiguration
    static class Clocks {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(T);
        }
    }

    @Autowired LeaderboardRepository leaderboard;
    @Autowired LeaderboardService service;
    @Autowired ProblemStatsRecorder recorder;
    @Autowired ProblemRepository problems;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;
    @Autowired MockMvc mvc;
    @MockitoBean PublicUserClient users;

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void pastTheLastTestsSnapshot() {
        clock.set(clock.instant().plus(Duration.ofDays(1)));
    }

    private UUID problem() {
        return problems.saveAndFlush(Problem.builder().title("p").problemSlug("lead-" + UUID.randomUUID())
                .status(ProblemStatus.ACTIVE.getValue()).timeLimit(1000).memoryLimit(256L).build()).getId();
    }

    private UUID verdict(UUID user, UUID problem, int verdict, UUID contest, Instant at) {
        UUID id = UUID.randomUUID();
        recorder.record(new SubmissionVerdictRecorded(id, problem, verdict, false, user, contest, at));
        return id;
    }

    private UUID frozenContest(Instant freezeAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO t_contests (id, slug, title, starts_at, ends_at, status, freeze_at, created_at, updated_at)
                VALUES (?, ?, 'Cup', ?, ?, 'PUBLISHED', ?, now(), now())""", id, "lead-" + id,
                T.atOffset(ZoneOffset.UTC), T.plus(Duration.ofHours(3)).atOffset(ZoneOffset.UTC),
                freezeAt.atOffset(ZoneOffset.UTC));
        return id;
    }

    private void assertSolved(UUID user, Integer solved) {
        assertThat(leaderboard.standings(clock.instant()).stream().filter(s -> s.userId().equals(user))
                .map(LeaderboardRepository.Standing::solved).findFirst().orElse(null)).isEqualTo(solved);
    }

    @Test
    void aProblemCountsOnceHoweverOftenAndWhereverItWasSolved() {
        UUID p = problem();
        verdict(alice, p, WA, null, T);
        verdict(alice, p, AC, null, T);
        verdict(alice, p, AC, null, T);
        verdict(alice, p, AC, frozenContest(T.plus(Duration.ofHours(2))), T.plusSeconds(60));

        assertSolved(alice, 1);
    }

    @Test
    void equalCountsShareARankAndTheNextOneSkips() {
        UUID p = problem(), q = problem();
        UUID carol = UUID.randomUUID();
        verdict(alice, p, AC, null, T);
        verdict(alice, q, AC, null, T);
        verdict(bob, p, AC, null, T);
        verdict(carol, q, AC, null, T);
        verdict(UUID.randomUUID(), q, WA, null, T);

        assertThat(leaderboard.standings(T)).extracting(s -> s.rank(), s -> s.solved())
                .containsExactly(tuple(1, 2), tuple(2, 1), tuple(2, 1));
    }

    @Test
    void aHiddenProblemAndAnAcceptTakenAwayByARejudgeNoLongerCount() {
        UUID hidden = problem(), rejudged = problem();
        verdict(alice, hidden, AC, null, T);
        UUID accepted = verdict(alice, rejudged, AC, null, T);
        assertSolved(alice, 2);

        jdbc.update("UPDATE t_problems SET status = 0 WHERE id = ?", hidden);
        assertSolved(alice, 1);
        recorder.record(new SubmissionVerdictRecorded(accepted, rejudged, WA, true, alice, null, T));
        problems.flush();
        assertSolved(alice, null);
    }

    @Test
    void whatAFreezeHidesCountsOnlyOnceItIsRevealed() {
        Instant freeze = T.plus(Duration.ofHours(2));
        UUID cup = frozenContest(freeze);
        clock.set(T.plus(Duration.ofHours(4)));
        verdict(alice, problem(), AC, cup, freeze.minusSeconds(1));
        verdict(alice, problem(), AC, cup, freeze);
        assertSolved(alice, 1);

        jdbc.update("UPDATE t_contests SET unfrozen_at = ? WHERE id = ?", clock.instant().atOffset(ZoneOffset.UTC), cup);
        assertSolved(alice, 2);
    }

    @Test
    void anyoneReadsItWithNamesWhereIdentityHasThem() throws Exception {
        UUID p = problem(), q = problem();
        verdict(alice, p, AC, null, T);
        verdict(alice, q, AC, null, T);
        verdict(bob, p, AC, null, T);
        when(users.byIds(anyCollection())).thenReturn(Map.of(alice, new PublicUser(alice, "alice", "Alice", null, null)));

        mvc.perform(get("/api/v1/leaderboard")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].rank").value(1))
                .andExpect(jsonPath("$.data[0].user.username").value("alice"))
                .andExpect(jsonPath("$.data[0].solved").value(2))
                .andExpect(jsonPath("$.data[1].user.username").isEmpty())
                .andExpect(jsonPath("$.pagination.totalElements").value(2));
        mvc.perform(get("/api/v1/leaderboard").param("page", "1").param("size", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].user.id").value(bob.toString()))
                .andExpect(jsonPath("$.data.length()").value(1));
        mvc.perform(get("/api/v1/leaderboard").param("page", "2147483647").param("size", "100"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void anImpossiblePageIsA400() throws Exception {
        for (String[] bad : new String[][] {{"page", "-1"}, {"page", "x"}, {"size", "0"}, {"size", "-5"}}) {
            mvc.perform(get("/api/v1/leaderboard").param(bad[0], bad[1])).andExpect(status().isBadRequest());
        }
    }

    @Test
    void oneReadServesAMinute() {
        when(users.byIds(anyCollection())).thenReturn(Map.of());
        assertThat(service.page(0, 20).getData()).isEmpty();
        verdict(alice, problem(), AC, null, T);

        clock.set(clock.instant().plusSeconds(59));
        assertThat(service.page(0, 20).getData()).isEmpty();
        clock.set(clock.instant().plusSeconds(1));
        assertThat(service.page(0, 20).getData()).hasSize(1);
    }
}
