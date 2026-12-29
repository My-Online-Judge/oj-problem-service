package vn.thanhtuanle.leaderboard;

import vn.thanhtuanle.contest.dto.ScoreboardUser;

/** One user's place: users who solved as many problems share a {@code rank}. */
public record LeaderboardRow(int rank, ScoreboardUser user, int solved) {
}
