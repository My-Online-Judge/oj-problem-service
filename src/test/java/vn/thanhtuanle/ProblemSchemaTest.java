package vn.thanhtuanle;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import vn.thanhtuanle.support.PostgresTest;

import java.sql.Connection;
import java.sql.Statement;
import java.util.UUID;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * problem-db is built by Flyway alone: V1 (the live schema) + V2 (statistics) + V3 (integrity) + V4 (statement text)
 * + V5 (the verdict a submission is counted under) + V6 (the test-case number high-water mark) + V7 (contests) + V8
 * (checker problems) + V9 (contest enrollment) + V10 (the generation a submission is counted under). The context
 * starting at all proves Hibernate's ddl-auto=validate accepts them for every entity.
 */
class ProblemSchemaTest extends PostgresTest {

    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;

    @Test
    void flywayBuildsTheWholeSchemaAndSeedsNothing() throws Exception {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class)).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14");
        // The shared database already holds what other test classes wrote, in whatever order they ran: whether the
        // migrations seed anything is read from a database of their own.
        String url = freshDatabase("seed");
        Flyway.configure().dataSource(url, PostgresTest.POSTGRES.getUsername(), PostgresTest.POSTGRES.getPassword()).load().migrate();
        assertThat(jdbcAt(url).queryForObject("SELECT count(*) FROM t_problems", Integer.class)).isZero();
    }

    /** The contest list reads by end time (running, upcoming and past are all split at ends_at). */
    @Test
    void v7IndexesContestsByEnd() {
        assertThat(jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = 'ix_contests_ends_at'",
                String.class)).endsWith("ON public.t_contests USING btree (ends_at)");
    }

    /** V6 reads the numbers out of the stored paths (<code>slug/N.in</code>), ignoring names that are not numbers. */
    @Test
    void v6BackfillsTheHighWaterMark() throws Exception {
        String url = freshDatabase("backfill");
        Flyway at5 = Flyway.configure().dataSource(url, PostgresTest.POSTGRES.getUsername(), PostgresTest.POSTGRES.getPassword())
                .target("5").load();
        at5.migrate();

        JdbcTemplate other = jdbcAt(url);
        UUID problem = UUID.randomUUID();
        other.update("""
                INSERT INTO t_problems (id, hardness_level, memory_limit, status, time_limit, created_at, updated_at, title, problem_slug)
                VALUES (?, 1, 64, 1, 1000, now(), now(), 'p', 'p')""", problem);
        for (String in : new String[] {"p/1.in", "p/7.in", "p/x.in"}) {
            other.update("""
                    INSERT INTO t_test_cases (id, problem_id, created_at, updated_at, input, output)
                    VALUES (?, ?, now(), now(), ?, ?)""", UUID.randomUUID(), problem, in, in.replace(".in", ".out"));
        }
        UUID empty = UUID.randomUUID();
        other.update("""
                INSERT INTO t_problems (id, hardness_level, memory_limit, status, time_limit, created_at, updated_at, title, problem_slug)
                VALUES (?, 1, 64, 1, 1000, now(), now(), 'q', 'q')""", empty);

        Flyway.configure().dataSource(url, PostgresTest.POSTGRES.getUsername(), PostgresTest.POSTGRES.getPassword()).load().migrate();

        assertThat(other.queryForObject("SELECT test_case_high_water FROM t_problems WHERE id = ?", Integer.class, problem))
                .isEqualTo(7);
        assertThat(other.queryForObject("SELECT test_case_high_water FROM t_problems WHERE id = ?", Integer.class, empty))
                .isZero();
    }

    /** Contests from before private contests and the freeze keep their kind, unfrozen and without a password. */
    @Test
    void v12KeepsTheContestsThereWere() throws Exception {
        String url = freshDatabase("contests");
        Flyway.configure().dataSource(url, PostgresTest.POSTGRES.getUsername(), PostgresTest.POSTGRES.getPassword())
                .target("11").load().migrate();
        JdbcTemplate other = jdbcAt(url);
        for (String kind : new String[] {"OPEN", "REQUIRED"}) {
            other.update("""
                    INSERT INTO t_contests (id, slug, title, starts_at, ends_at, status, created_at, updated_at, enrollment)
                    VALUES (?, ?, 'c', now(), now() + interval '1 hour', 'PUBLISHED', now(), now(), ?)""",
                    UUID.randomUUID(), kind.toLowerCase(), kind);
        }

        Flyway.configure().dataSource(url, PostgresTest.POSTGRES.getUsername(), PostgresTest.POSTGRES.getPassword()).load().migrate();

        assertThat(other.queryForList("""
                SELECT enrollment FROM t_contests
                WHERE password_hash IS NULL AND freeze_at IS NULL AND unfrozen_at IS NULL ORDER BY slug""", String.class))
                .containsExactly("OPEN", "REQUIRED");
    }

    /** V13 only adds: verdicts from before it stay as they were, and a practice one still names nobody. */
    @Test
    void v13KeepsTheVerdictsThereWere() throws Exception {
        String url = freshDatabase("verdicts");
        Flyway.configure().dataSource(url, PostgresTest.POSTGRES.getUsername(), PostgresTest.POSTGRES.getPassword())
                .target("12").load().migrate();
        JdbcTemplate other = jdbcAt(url);
        other.update("INSERT INTO t_processed_verdicts (submission_id, processed_at, last_status) VALUES (?, now(), 0)",
                UUID.randomUUID());

        Flyway.configure().dataSource(url, PostgresTest.POSTGRES.getUsername(), PostgresTest.POSTGRES.getPassword()).load().migrate();

        assertThat(other.queryForObject("SELECT count(*) FROM t_processed_verdicts WHERE user_id IS NULL AND last_status = 0",
                Integer.class)).isEqualTo(1);
        assertThat(other.queryForObject("SELECT count(*) FROM t_virtual_runs", Integer.class)).isZero();
    }

    /** An empty database of its own in the shared container, for a migration run nothing else has touched. */
    private String freshDatabase(String prefix) throws Exception {
        String db = prefix + "_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + db);
        }
        return PostgresTest.POSTGRES.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + db + "$1");
    }

    private static JdbcTemplate jdbcAt(String url) {
        return new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                url, PostgresTest.POSTGRES.getUsername(), PostgresTest.POSTGRES.getPassword()));
    }
}
