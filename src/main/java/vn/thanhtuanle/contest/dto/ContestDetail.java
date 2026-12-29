package vn.thanhtuanle.contest.dto;

import vn.thanhtuanle.contest.ContestEnrollment;
import vn.thanhtuanle.contest.ContestPhase;
import vn.thanhtuanle.contest.ContestStatus;
import vn.thanhtuanle.contest.virtual.VirtualRun;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One contest. {@code problems} is empty for a DRAFT and before the start, except for a caller with both
 * {@code contest:update} and {@code problem:update}; {@code problemCount} says how many there are either way, so
 * the page can tell "5 problems, hidden until the start" from a contest with none. {@code myProgress} is the
 * caller's progress by label, for the problems the caller has tried, and empty for an anonymous caller.
 * {@code membersOnly}: this is a private contest the caller has not joined, so the description is left out too.
 * {@code freezeAt} is when the scoreboard freezes (null: never); {@code frozen}, whether it is frozen now.
 * {@code id} names the contest in submission-service. {@code virtualRun} is the caller's latest virtual run, or null.
 */
public record ContestDetail(UUID id, String slug, String title, String description, Instant startsAt, Instant endsAt,
        ContestStatus status, ContestPhase phase, List<ContestProblemView> problems, int problemCount,
        Map<String, ProblemProgress> myProgress, Instant serverTime, ContestEnrollment enrollment, int enrolledCount,
        boolean enrolled, boolean membersOnly, Instant freezeAt, boolean frozen,
        VirtualRun virtualRun) {
}
