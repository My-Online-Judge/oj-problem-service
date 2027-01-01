package vn.thanhtuanle.problem;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.stereotype.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import vn.thanhtuanle.common.enums.ProblemStatus;
import vn.thanhtuanle.entity.Problem;
import vn.thanhtuanle.problem.dto.ProblemStatisticProjection;
import vn.thanhtuanle.problem.dto.ProblemStatisticsInfo;
import vn.thanhtuanle.problem.dto.ProblemTagRow;
import vn.thanhtuanle.problem.dto.TagCountRow;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ProblemRepository extends JpaRepository<Problem, UUID>, JpaSpecificationExecutor<Problem> {

    /**
     * Per problem: every counted submission, and the accepted ones (SubmissionResult.ACCEPTED = 0). The view leaves out
     * what a frozen scoreboard hides.
     */
    String STATS_BY_PROBLEM = """
            SELECT problem_id,
                   SUM(submission_count) AS total,
                   SUM(CASE WHEN verdict = 0 THEN submission_count ELSE 0 END) AS accepted
            FROM v_public_problem_stats
            GROUP BY problem_id""";

    /** True for every problem ever created with this slug, deleted ones included: a slug is never reused. */
    boolean existsByProblemSlug(String problemSlug);

    Page<Problem> findByTitleContainingIgnoreCase(String title, Pageable pageable);

    Optional<Problem> findByProblemSlugAndStatusNot(String problemSlug, int status);

    /** The problem with this slug, unless it was deleted. */
    default Optional<Problem> findLiveBySlug(String problemSlug) {
        return findByProblemSlugAndStatusNot(problemSlug, ProblemStatus.DELETED.getValue());
    }

    /** The live problem with this slug, row-locked until the transaction ends: serialises test-case changes. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Problem p WHERE p.problemSlug = :slug AND p.status <> 2") // 2 = ProblemStatus.DELETED
    Optional<Problem> findBySlugForUpdate(@Param("slug") String slug);

    /** The slugs of every problem that is not deleted. */
    @Query("SELECT p.problemSlug FROM Problem p WHERE p.status <> 2") // 2 = ProblemStatus.DELETED
    List<String> findLiveSlugs();

    /** Those of these slugs whose problem is ACTIVE (status 1), in no particular order. */
    @Query("SELECT p.problemSlug FROM Problem p WHERE p.problemSlug IN :slugs AND p.status = 1")
    List<String> findActiveSlugsIn(@Param("slugs") Collection<String> slugs);

    /**
     * {@code '%' || :search || '%'} with {@code \}, {@code %} and {@code _} in the search escaped (the escape
     * character is {@code \}), so that the search is matched as literal text.
     */
    String SEARCH_PATTERN = "CONCAT('%', replace(replace(replace(:search, '\\', '\\\\'), '%', '\\%'), '_', '\\_'), '%')";

    /** The description without the data of its embedded images, whose letters would match a search by chance. */
    String SEARCHED_DESCRIPTION = "regexp_replace(p.description, 'data:[^;,]*;base64,[A-Za-z0-9+/=]*', '', 'g')";

    /**
     * The WHERE of {@link #findProblemsWithStats}, shared by the page query and its count so they cannot drift.
     * The search matches the title, the description or the slug (slugs are public), as literal text: {@code %} and
     * {@code _} in it are not wildcards. Status 2 = DELETED (never listed); status 1 = ACTIVE, the only status a
     * caller without {@code includeInactive} may see.
     */
    String PROBLEM_FILTER = "WHERE (:search IS NULL OR p.title ILIKE " + SEARCH_PATTERN + " ESCAPE '\\'\n"
            + "       OR " + SEARCHED_DESCRIPTION + " ILIKE " + SEARCH_PATTERN + " ESCAPE '\\'\n"
            + "       OR p.problem_slug ILIKE " + SEARCH_PATTERN + " ESCAPE '\\')\n"
            + """
              AND (:status IS NULL OR p.status = :status)
              AND (:hardnessLevel IS NULL OR p.hardness_level = :hardnessLevel)
              AND (:tag IS NULL OR EXISTS (SELECT 1 FROM t_problem_tags t WHERE t.problem_id = p.id AND t.tag = :tag))
              AND p.status <> 2 /* ProblemStatus.DELETED */
              AND (:includeInactive = TRUE OR p.status = 1 /* ProblemStatus.ACTIVE */)
            """;

    /**
     * Every live problem with its submission totals (terminal verdicts only, from v_public_problem_stats), without its
     * statement: that can hold images, and no list shows it.
     */
    @Query(value = """
            SELECT
                p.id, p.created_at, p.updated_at, p.created_by, p.updated_by, p.title, p.subject, p.time_limit,
                p.memory_limit, p.hardness_level, p.problem_slug, p.status, p.spj,
                CAST(COALESCE(st.total, 0) AS integer) AS totalSubmission,
                CAST(COALESCE(st.accepted, 0) AS integer) AS acceptedSubmission
            FROM t_problems p
            LEFT JOIN (""" + STATS_BY_PROBLEM + """
            ) st ON st.problem_id = p.id
            """ + PROBLEM_FILTER, countQuery = "SELECT count(*) FROM t_problems p " + PROBLEM_FILTER, nativeQuery = true)
    Page<ProblemStatisticProjection> findProblemsWithStats(String search, Integer status, Integer hardnessLevel,
            String tag, boolean includeInactive, Pageable pageable);

    /** Tag vocabulary over active problems (ProblemStatus.ACTIVE = 1): most used first, then alphabetical. */
    @Query(value = """
            SELECT t.tag AS tag, count(*) AS count
            FROM t_problem_tags t JOIN t_problems p ON p.id = t.problem_id
            WHERE p.status = 1
            GROUP BY t.tag
            ORDER BY count(*) DESC, t.tag ASC
            """, nativeQuery = true)
    List<TagCountRow> findTagVocabulary();

    @Query(value = "SELECT problem_id AS problemId, tag AS tag FROM t_problem_tags WHERE problem_id IN (:ids) ORDER BY problem_id, tag", nativeQuery = true)
    List<ProblemTagRow> findTagsByProblemIds(@Param("ids") Collection<UUID> ids);

    @Query(value = """
            SELECT
                p.*,
                CAST(COALESCE(st.total, 0) AS integer) AS totalSubmission,
                CAST(COALESCE(st.accepted, 0) AS integer) AS acceptedSubmission
            FROM t_problems p
            LEFT JOIN (""" + STATS_BY_PROBLEM + """
            ) st ON st.problem_id = p.id
            WHERE p.problem_slug = :slug
              AND p.status <> 2 /* ProblemStatus.DELETED */
            """, nativeQuery = true)
    Optional<ProblemStatisticProjection> findByProblemSlugWithStats(@Param("slug") String slug);

    @Query(value = "SELECT verdict AS result, submission_count AS count FROM v_public_problem_stats WHERE problem_id = :problemId", nativeQuery = true)
    List<ProblemStatisticsInfo> countSubmissionsByResult(@Param("problemId") UUID problemId);
}
