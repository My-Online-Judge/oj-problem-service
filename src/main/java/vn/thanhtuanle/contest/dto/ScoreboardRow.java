package vn.thanhtuanle.contest.dto;

import java.util.Map;

/**
 * One contestant's line: rows with equal {@code solved} and {@code penalty} share a {@code rank}. {@code problems}
 * holds a cell per label the contestant has something counted on, in label order.
 * {@code virtual}: the caller's own virtual run, at the place it would take. The ranks around it do not count it.
 */
public record ScoreboardRow(int rank, ScoreboardUser user, int solved, long penalty, Map<String, ProblemCell> problems,
        boolean virtual) {

    public ScoreboardRow(int rank, ScoreboardUser user, int solved, long penalty, Map<String, ProblemCell> problems) {
        this(rank, user, solved, penalty, problems, false);
    }
}
