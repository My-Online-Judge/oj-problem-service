package vn.thanhtuanle.contest.message;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.thanhtuanle.common.enums.ProblemStatus;
import vn.thanhtuanle.contest.ContestEnrollment;
import vn.thanhtuanle.contest.ContestService;
import vn.thanhtuanle.contest.ContestStatus;
import vn.thanhtuanle.contest.dto.ContestRequest;
import vn.thanhtuanle.contest.enrollment.EnrollmentService;
import vn.thanhtuanle.entity.Problem;
import vn.thanhtuanle.oj.common.identity.PublicUser;
import vn.thanhtuanle.oj.common.identity.PublicUserClient;
import vn.thanhtuanle.oj.common.security.OjJwtDecoders;
import vn.thanhtuanle.problem.ProblemRepository;
import vn.thanhtuanle.support.MutableClock;
import vn.thanhtuanle.support.PostgresTest;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Announcements and questions through HTTP over real Postgres: who reads, asks and answers what. */
@AutoConfigureMockMvc
class ContestMessagesTest extends PostgresTest {

    private static final Instant T = Instant.parse("2026-10-21T02:00:00Z");

    @TestConfiguration
    static class Clocks {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(T);
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ContestService contests;
    @Autowired EnrollmentService enrollments;
    @Autowired ProblemRepository problems;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;
    @MockitoBean PublicUserClient users;

    private final UUID admin = UUID.randomUUID();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();
    private String problem;
    private String slug;

    @BeforeEach
    void runningContest() {
        problem = "msg-p-" + UUID.randomUUID();
        problems.saveAndFlush(Problem.builder().title("Sum").problemSlug(problem)
                .status(ProblemStatus.ACTIVE.getValue()).timeLimit(1000).memoryLimit(256L).build());
        when(users.byIds(anyCollection())).thenReturn(Map.of(alice, new PublicUser(alice, "alice", "Alice", null, null)));
        contest(ContestEnrollment.OPEN, null);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM t_contests WHERE slug LIKE 'c-msg-%'");
        jdbc.update("DELETE FROM t_admin_audit WHERE path LIKE '%/c-msg-%'");
        jdbc.update("DELETE FROM t_problems WHERE problem_slug = ?", problem);
    }

    private void contest(ContestEnrollment kind, String password) {
        clock.set(T.minusSeconds(60));
        slug = "c-msg-" + UUID.randomUUID().toString().substring(0, 8);
        contests.create(new ContestRequest(slug, "Cup", null, T, T.plus(Duration.ofHours(3)), ContestStatus.PUBLISHED,
                List.of(problem), kind, password, null), true);
        clock.set(T.plusSeconds(60));
    }

    private ResultActions as(UUID user, MockHttpServletRequestBuilder request, String body) throws Exception {
        if (user != null) {
            var token = SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j.subject("u").claim(OjJwtDecoders.UID_CLAIM, user.toString()));
            request.with(user.equals(admin) ? token.authorities(new SimpleGrantedAuthority("contest:update")) : token.authorities());
        }
        return mvc.perform(body == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String url(String path) {
        return "/api/v1/contests/" + slug + path;
    }

    private ResultActions read(UUID user) throws Exception {
        return as(user, get(url("/messages")), null).andExpect(status().isOk());
    }

    private void ask(UUID user, String body) throws Exception {
        as(user, post(url("/questions")), "{\"problemLabel\": \"A\", \"body\": \"" + body + "\"}")
                .andExpect(status().isCreated());
    }

    private UUID onlyQuestion() {
        return jdbc.queryForObject("SELECT q.id FROM t_contest_questions q JOIN t_contests c ON c.id = q.contest_id WHERE c.slug = ?",
                UUID.class, slug);
    }

    @Test
    void anAnnouncementReachesEveryoneAndOnlyAManagerWritesOne() throws Exception {
        as(null, post(url("/announcements")), "{\"body\": \"x\"}").andExpect(status().isUnauthorized());
        as(alice, post(url("/announcements")), "{\"body\": \"x\"}").andExpect(status().isForbidden());
        as(admin, post(url("/announcements")), "{\"body\": \" <b>Problem A</b> is fixed \"}").andExpect(status().isCreated());

        read(null).andExpect(jsonPath("$.data.announcements[0].body").value("<b>Problem A</b> is fixed"))
                .andExpect(jsonPath("$.data.canAsk").value(false));

        UUID id = jdbc.queryForObject("SELECT a.id FROM t_contest_announcements a JOIN t_contests c ON c.id = a.contest_id WHERE c.slug = ?",
                UUID.class, slug);
        as(alice, delete(url("/announcements/" + id)), null).andExpect(status().isForbidden());
        as(admin, delete(url("/announcements/" + id)), null).andExpect(status().isOk());
        as(admin, delete(url("/announcements/" + id)), null).andExpect(status().isOk());
        read(null).andExpect(jsonPath("$.data.announcements").isEmpty());
    }

    @Test
    void aQuestionIsPrivateUntilItsAnswerIsPublished() throws Exception {
        ask(alice, "Is n positive?");
        read(alice).andExpect(jsonPath("$.data.questions[0].mine").value(true))
                .andExpect(jsonPath("$.data.questions[0].problemLabel").value("A"));
        read(bob).andExpect(jsonPath("$.data.questions").isEmpty());
        read(null).andExpect(jsonPath("$.data.questions").isEmpty());
        read(admin).andExpect(jsonPath("$.data.questions[0].askedBy.username").value("alice"));

        String answer = url("/questions/" + onlyQuestion() + "/answer");
        as(alice, put(answer), "{\"answer\": \"Yes\"}").andExpect(status().isForbidden());
        as(admin, put(answer), "{\"answer\": \"Yes\", \"published\": false}").andExpect(status().isOk());
        read(alice).andExpect(jsonPath("$.data.questions[0].answer").value("Yes"));
        read(bob).andExpect(jsonPath("$.data.questions").isEmpty());

        as(admin, put(answer), "{\"answer\": \"Yes, always\", \"published\": true}").andExpect(status().isOk());
        read(bob).andExpect(jsonPath("$.data.questions[0].answer").value("Yes, always"))
                .andExpect(jsonPath("$.data.questions[0].mine").value(false))
                .andExpect(jsonPath("$.data.questions[0].askedBy").isEmpty());
    }

    @Test
    void theSixthOpenQuestionIsRefusedEvenWhenSentTogether() throws Exception {
        List<Integer> statuses = IntStream.range(0, 8).mapToObj(i -> CompletableFuture.supplyAsync(() -> {
            try {
                return as(alice, post(url("/questions")), "{\"body\": \"q" + i + "\"}").andReturn().getResponse().getStatus();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        })).toList().stream().map(CompletableFuture::join).toList();

        assertThat(statuses).filteredOn(s -> s == 201).hasSize(5);
        assertThat(statuses).filteredOn(s -> s == 409).hasSize(3);
        ask(bob, "mine is counted apart");
    }

    @Test
    void questionsAreForContestantsWhileItRuns() throws Exception {
        String question = "{\"body\": \"q\"}";
        as(null, post(url("/questions")), question).andExpect(status().isUnauthorized());
        clock.set(T.minusSeconds(1));
        as(alice, post(url("/questions")), question).andExpect(status().isConflict());
        clock.set(T.plus(Duration.ofHours(3)));
        as(alice, post(url("/questions")), question).andExpect(status().isConflict());

        contest(ContestEnrollment.REQUIRED, null);
        as(alice, post(url("/questions")), question).andExpect(status().isConflict());
        enrollments.enroll(slug, alice, false);
        as(alice, post(url("/questions")), question).andExpect(status().isCreated());
    }

    @Test
    void aStrangerReadsNothingOfAPrivateContest() throws Exception {
        contest(ContestEnrollment.PASSWORD, "sesame");
        as(alice, get(url("/messages")), null).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CONTEST_MEMBERS_ONLY"));
        as(alice, post(url("/questions")), "{\"body\": \"q\"}").andExpect(status().isForbidden());
        contest(ContestEnrollment.INVITE, null);
        as(alice, get(url("/messages")), null).andExpect(status().isNotFound());
        read(admin);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"body\": \"  \"}", "{\"body\": \"a\\u0000b\"}", "{\"body\": \"q\", \"problemLabel\": \"AB\"}",
            "{\"body\": \"q\", \"problemLabel\": \"Z\"}", "not json"})
    void aBadQuestionIs400(String body) throws Exception {
        as(alice, post(url("/questions")), body).andExpect(status().isBadRequest());
    }

    @Test
    void aTooLongTextOrAnUnknownQuestionIsRefused() throws Exception {
        as(alice, post(url("/questions")), "{\"body\": \"" + "x".repeat(2001) + "\"}").andExpect(status().isBadRequest());
        as(admin, post(url("/announcements")), "{\"body\": \"" + "x".repeat(4001) + "\"}").andExpect(status().isBadRequest());
        as(admin, put(url("/questions/" + UUID.randomUUID() + "/answer")), "{\"answer\": \"x\"}").andExpect(status().isNotFound());
        as(admin, put(url("/questions/nope/answer")), "{\"answer\": \"x\"}").andExpect(status().isBadRequest());
    }
}
