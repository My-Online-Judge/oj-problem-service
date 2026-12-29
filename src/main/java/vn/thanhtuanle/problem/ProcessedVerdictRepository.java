package vn.thanhtuanle.problem;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import vn.thanhtuanle.entity.ProcessedVerdict;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

public interface ProcessedVerdictRepository extends JpaRepository<ProcessedVerdict, UUID> {

    /** The contest, submitter and problem a contest submission's row carries (V7's columns). */
    interface ContestKey {
        UUID getContestId();

        UUID getUserId();

        UUID getProblemId();
    }

    /**
     * @param lastGeneration the verdict's generation, or null for a verdict without one
     * @return 1 the first time this submission is seen (counted under {@code lastStatus}), 0 every time after
     */
    @Modifying
    @Query(value = """
            INSERT INTO t_processed_verdicts (submission_id, processed_at, last_status, last_generation)
            VALUES (:submissionId, :processedAt, :lastStatus, CAST(:lastGeneration AS integer))
            ON CONFLICT (submission_id) DO NOTHING""", nativeQuery = true)
    int markProcessed(@Param("submissionId") UUID submissionId, @Param("processedAt") LocalDateTime processedAt,
                      @Param("lastStatus") int lastStatus, @Param("lastGeneration") Integer lastGeneration);

    /** The submission's row, locked until the transaction ends: two verdicts of one submission take turns. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ProcessedVerdict> findForUpdateBySubmissionId(UUID submissionId);

    /** The key {@link #attachContest} put on the submission's row, or empty for practice and unseen submissions. */
    @Query(value = """
            SELECT contest_id AS contestId, user_id AS userId, problem_id AS problemId
            FROM t_processed_verdicts WHERE submission_id = :submissionId AND contest_id IS NOT NULL""", nativeQuery = true)
    Optional<ContestKey> findContestKey(@Param("submissionId") UUID submissionId);

    /**
     * Puts the contest submission's contest, submitter, problem and submit time on its row (V7's columns, which the
     * entity does not map): its contest score is recomputed from these rows. Flushes the persistence context first,
     * so that a rejudge's new {@code last_status} is in the table before that recompute (plain SQL) reads it.
     *
     * @return 1, or 0 when the submission has no row
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE t_processed_verdicts
            SET contest_id = :contestId, user_id = :userId, problem_id = :problemId, submitted_at = :submittedAt
            WHERE submission_id = :submissionId""", nativeQuery = true)
    int attachContest(@Param("submissionId") UUID submissionId, @Param("contestId") UUID contestId,
                      @Param("userId") UUID userId, @Param("problemId") UUID problemId,
                      @Param("submittedAt") Instant submittedAt);

    /**
     * Puts the submitter, problem and submit time on a practice submission's row: the leaderboard and virtual contests
     * read them there. A row {@link #attachContest} wrote stays as it is.
     */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE t_processed_verdicts
            SET user_id = :userId, problem_id = :problemId, submitted_at = :submittedAt
            WHERE submission_id = :submissionId AND contest_id IS NULL""", nativeQuery = true)
    void attachSubmitter(@Param("submissionId") UUID submissionId, @Param("userId") UUID userId,
                         @Param("problemId") UUID problemId, @Param("submittedAt") Instant submittedAt);
}
