package vn.thanhtuanle.problem.packaging;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import vn.thanhtuanle.problem.dto.CreateProblemDto;
import vn.thanhtuanle.problem.dto.TestCasePoints;

import java.util.List;
import java.util.Map;

/**
 * {@code problem.json}, the first entry of a problem package; the test cases follow as {@code testcases/<name>.in} and
 * {@code testcases/<name>.out}. {@code samples} names the test cases shown to users, {@code points} those with
 * points or a subtask (absent when no test case has any).
 */
public record ProblemPackage(int schemaVersion, CreateProblemDto problem, List<String> samples,
                             @JsonInclude(JsonInclude.Include.NON_EMPTY)
                             Map<String, @NotNull @Valid TestCasePoints> points) {

    public static final int SCHEMA_VERSION = 1;
}
