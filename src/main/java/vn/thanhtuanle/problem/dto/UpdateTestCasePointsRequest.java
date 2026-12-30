package vn.thanhtuanle.problem.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import java.util.Map;
import java.util.UUID;

/** The new points by test case id; a test case left out keeps its own. */
public record UpdateTestCasePointsRequest(@NotNull Map<UUID, @NotNull @Valid TestCasePoints> testCases) {
}
