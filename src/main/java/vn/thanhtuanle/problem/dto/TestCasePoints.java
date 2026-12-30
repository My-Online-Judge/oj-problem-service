package vn.thanhtuanle.problem.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import vn.thanhtuanle.entity.TestCase;

import java.math.BigDecimal;

/**
 * A test case's points and its subtask (null: none), as the admin sets them and as a package carries them. Decimals, so
 * that {@code 1.5} is refused: Jackson would silently cut it to 1 for an integer field.
 */
public record TestCasePoints(
        @NotNull @Digits(integer = 4, fraction = 0) @Min(0) @Max(1000) BigDecimal points,
        @Digits(integer = 3, fraction = 0) @Min(1) @Max(100) BigDecimal subtask) {

    public static TestCasePoints of(TestCase tc) {
        return new TestCasePoints(BigDecimal.valueOf(tc.getPoints()),
                tc.getSubtask() == null ? null : BigDecimal.valueOf(tc.getSubtask()));
    }

    public void applyTo(TestCase tc) {
        tc.setPoints(points.intValue());
        tc.setSubtask(subtask == null ? null : subtask.intValue());
    }
}
