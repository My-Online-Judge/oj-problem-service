package vn.thanhtuanle.contest.dto;

import java.util.List;

/**
 * The contest's labels in contest order, and its contestants by rank. {@code frozen}: contestants see the board as it
 * stood at the freeze, with the later tries as {@code pending}; for an editor the rows are the real ones even then.
 */
public record ScoreboardResponse(List<String> labels, List<ScoreboardRow> rows, boolean frozen) {
}
