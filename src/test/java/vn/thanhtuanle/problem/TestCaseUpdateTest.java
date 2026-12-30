package vn.thanhtuanle.problem;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import vn.thanhtuanle.entity.Problem;
import vn.thanhtuanle.entity.TestCase;
import vn.thanhtuanle.oj.common.web.error.ResourceNotFoundException;
import vn.thanhtuanle.problem.dto.TestCasePoints;
import vn.thanhtuanle.problem.dto.TestCaseResponse;
import vn.thanhtuanle.problem.dto.TestCaseSummary;
import vn.thanhtuanle.support.PostgresTest;
import vn.thanhtuanle.testcase.BundleFile;
import vn.thanhtuanle.testcase.InMemoryTestCaseSourceStore;
import vn.thanhtuanle.testcase.TestCaseBundleException;
import vn.thanhtuanle.testcase.TestCaseBundleStore;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Test-case list previews, read one and update, on Postgres; the add/update race needs the problem row lock. */
class TestCaseUpdateTest extends PostgresTest {

    @TestConfiguration
    static class Sources {
        @Bean
        @Primary
        InMemoryTestCaseSourceStore inMemorySources() {
            return new InMemoryTestCaseSourceStore();
        }
    }

    @Autowired TestCaseService service;
    @Autowired ProblemRepository repo;
    @Autowired JdbcTemplate jdbc;
    @Autowired InMemoryTestCaseSourceStore sources;
    @Autowired PlatformTransactionManager tm;
    @MockitoBean TestCaseBundleStore bundleStore;

    private String slug;
    private UUID firstId;

    @BeforeEach
    void setUp() {
        slug = "tc-upd-" + UUID.randomUUID();
        Problem problem = Problem.builder().title("t").problemSlug(slug).timeLimit(1000).memoryLimit(64L)
                .hardnessLevel(1).testCases(new ArrayList<>()).build();
        TestCase first = TestCase.builder().input(slug + "/1.in").output(slug + "/1.out").sample(true)
                .problem(problem).build();
        problem.getTestCases().add(first);
        sources.put(slug + "/1.in", "1 2\n".getBytes(StandardCharsets.UTF_8));
        sources.put(slug + "/1.out", "3\n".getBytes(StandardCharsets.UTF_8));
        firstId = repo.saveAndFlush(problem).getTestCases().get(0).getId();
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM t_test_cases WHERE problem_id IN (SELECT id FROM t_problems WHERE problem_slug LIKE 'tc-upd-%')");
        jdbc.update("DELETE FROM t_problems WHERE problem_slug LIKE 'tc-upd-%'");
        Mockito.reset(bundleStore);
    }

    private static MockMultipartFile part(String name, String content) {
        return new MockMultipartFile(name, name, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void listReturnsSummariesWithoutContent() {
        String big = ("é".repeat(100) + "\n").repeat(10); // 1010 chars, 2010 bytes
        sources.put(slug + "/1.in", big.getBytes(StandardCharsets.UTF_8));

        List<TestCaseSummary> list = service.listTestCases(slug);

        assertThat(list).hasSize(1);
        TestCaseSummary s = list.get(0);
        assertThat(s.id()).isEqualTo(firstId);
        assertThat(s.name()).isEqualTo("1");
        assertThat(s.sample()).isTrue();
        assertThat(s.inputSize()).isEqualTo(big.getBytes(StandardCharsets.UTF_8).length);
        assertThat(s.outputSize()).isEqualTo(2);
        assertThat(s.inputPreview().length()).isLessThanOrEqualTo(256);
        assertThat(big).startsWith(s.inputPreview());
        assertThat(s.outputPreview()).isEqualTo("3\n");
    }

    @Test
    void getOneReturnsFullContent() {
        TestCaseResponse r = service.getTestCase(slug, firstId);

        assertThat(r.getInput()).isEqualTo("1 2\n");
        assertThat(r.getOutput()).isEqualTo("3\n");
        assertThat(r.getName()).isEqualTo("1");
        assertThat(r.isSample()).isTrue();
    }

    @Test
    void updateRewritesBothFilesAndKeepsSample() throws Exception {
        TestCaseSummary s = service.updateTestCase(slug, firstId, part("input", "10 20\n"), part("output", "30\n"));

        assertThat(new String(sources.files.get(slug + "/1.in"), StandardCharsets.UTF_8)).isEqualTo("10 20\n");
        assertThat(new String(sources.files.get(slug + "/1.out"), StandardCharsets.UTF_8)).isEqualTo("30\n");
        assertThat(s.sample()).isTrue();
        assertThat(s.name()).isEqualTo("1");
        assertThat(s.inputSize()).isEqualTo(6);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BundleFile>> files = ArgumentCaptor.forClass(List.class);
        verify(bundleStore).publish(eq(slug), files.capture());
        BundleFile one = files.getValue().stream().filter(f -> f.name().equals("1.in")).findFirst().orElseThrow();
        assertThat(new String(one.content(), StandardCharsets.UTF_8)).isEqualTo("10 20\n");
    }

    @Test
    void updateUnknownIdIs404() {
        assertThatThrownBy(() -> service.updateTestCase(slug, UUID.randomUUID(), part("input", "a"), part("output", "b")))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.getTestCase(slug, UUID.randomUUID()))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void unknownSlugIs404ForGetOneAndUpdate() {
        assertThatThrownBy(() -> service.getTestCase("no-such-slug", firstId))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.updateTestCase("no-such-slug", firstId, part("input", "a"), part("output", "b")))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void updateWaitsWhileAnotherTransactionHoldsTheProblemRow() throws Exception {
        assertBlockedWhileLocked(() -> service.updateTestCase(slug, firstId, part("input", "n\n"), part("output", "m\n")));
    }

    @Test
    void addWaitsWhileAnotherTransactionHoldsTheProblemRow() throws Exception {
        assertBlockedWhileLocked(() -> service.addTestCase(slug, part("input", "n\n"), part("output", "m\n")));
    }

    private static TestCasePoints points(int points, Integer subtask) {
        return new TestCasePoints(BigDecimal.valueOf(points), subtask == null ? null : BigDecimal.valueOf(subtask));
    }

    private UUID addSecond() throws Exception {
        service.addTestCase(slug, part("input", "n\n"), part("output", "m\n"));
        return service.listTestCases(slug).get(1).id();
    }

    @Test
    void setPointsStoresThemAndPublishesThemInTheBundle() throws Exception {
        UUID secondId = addSecond();

        service.setPoints(slug, Map.of(firstId, points(40, null), secondId, points(60, 1)));

        assertThat(service.listTestCases(slug)).extracting(TestCaseSummary::points, TestCaseSummary::subtask)
                .containsExactly(tuple(40, null), tuple(60, 1));
        assertThat(publishedInfo()).contains("\"points\" : 40").contains("\"points\" : 60").contains("\"subtask\" : 1");
    }

    @Test
    void setPointsKeepsThoseOfATestLeftOutAndANewTestHasNone() throws Exception {
        service.setPoints(slug, Map.of(firstId, points(40, 2)));
        UUID secondId = addSecond();
        assertThat(service.listTestCases(slug)).extracting(TestCaseSummary::points, TestCaseSummary::subtask)
                .containsExactly(tuple(40, 2), tuple(0, null));

        service.setPoints(slug, Map.of(secondId, points(5, null)));

        assertThat(service.listTestCases(slug)).extracting(TestCaseSummary::points, TestCaseSummary::subtask)
                .containsExactly(tuple(40, 2), tuple(5, null));
    }

    @Test
    void setPointsOfATestOfAnotherProblemChangesAndPublishesNothing() {
        Map<UUID, TestCasePoints> withAStranger = new LinkedHashMap<>();
        withAStranger.put(firstId, points(40, null));
        withAStranger.put(UUID.randomUUID(), points(60, null));

        assertThatThrownBy(() -> service.setPoints(slug, withAStranger)).isInstanceOf(IllegalArgumentException.class);

        assertThat(service.listTestCases(slug)).extracting(TestCaseSummary::points).containsExactly(0);
        verify(bundleStore, never()).publish(any(), any());
    }

    @Test
    void setPointsKeepsTheOldOnesWhenTheBundleCannotBePublished() {
        when(bundleStore.publish(eq(slug), any())).thenThrow(new TestCaseBundleException("MinIO is down"));

        assertThatThrownBy(() -> service.setPoints(slug, Map.of(firstId, points(40, 1))))
                .isInstanceOf(TestCaseBundleException.class);

        assertThat(service.listTestCases(slug)).extracting(TestCaseSummary::points, TestCaseSummary::subtask)
                .containsExactly(tuple(0, null));
    }

    @Test
    void setPointsOfAnUnknownProblemIs404() {
        assertThatThrownBy(() -> service.setPoints("no-such-slug", Map.of(firstId, points(1, null))))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void setPointsWaitsWhileAnotherTransactionHoldsTheProblemRow() throws Exception {
        assertBlockedWhileLocked(() -> {
            service.setPoints(slug, Map.of(firstId, points(40, null)));
            return null;
        });
    }

    @Test
    void concurrentAddsGetDistinctNamesAndTheBundleMatchesTheRows() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> done = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            String body = "added " + i + "\n";
            done.add(pool.submit(() -> {
                go.await();
                return service.addTestCase(slug, part("input", body), part("output", "o\n"));
            }));
        }
        go.countDown();
        for (Future<?> f : done) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        List<String> inputs = jdbc.queryForList("""
                SELECT tc.input FROM t_test_cases tc JOIN t_problems p ON p.id = tc.problem_id
                WHERE p.problem_slug = ?""", String.class, slug);
        assertThat(inputs).containsExactlyInAnyOrder(slug + "/1.in", slug + "/2.in", slug + "/3.in");
        assertThat(publishedInputNames()).containsExactlyInAnyOrder("1.in", "2.in", "3.in");
    }

    /** Holds the problem row in one transaction; the operation, on another thread, must not finish until it is released. */
    private void assertBlockedWhileLocked(Callable<?> operation) throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> holder = pool.submit(() -> new TransactionTemplate(tm).executeWithoutResult(tx -> {
                repo.findBySlugForUpdate(slug).orElseThrow();
                locked.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

            Future<?> op = pool.submit(operation);
            assertThatThrownBy(() -> op.get(500, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);

            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
            op.get(10, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    private String publishedInfo() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BundleFile>> files = ArgumentCaptor.forClass(List.class);
        verify(bundleStore, atLeastOnce()).publish(eq(slug), files.capture());
        return files.getValue().stream().filter(f -> f.name().equals("info")).findFirst()
                .map(f -> new String(f.content(), StandardCharsets.UTF_8)).orElseThrow();
    }

    private List<String> publishedInputNames() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<BundleFile>> files = ArgumentCaptor.forClass(List.class);
        verify(bundleStore, atLeastOnce()).publish(eq(slug), files.capture());
        return files.getValue().stream().map(BundleFile::name).filter(n -> n.endsWith(".in")).toList();
    }
}
