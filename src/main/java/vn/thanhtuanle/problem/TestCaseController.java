package vn.thanhtuanle.problem;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import vn.thanhtuanle.common.constant.AppProperties;
import vn.thanhtuanle.common.constant.Routes;
import vn.thanhtuanle.oj.common.web.payload.ApiResponse;
import vn.thanhtuanle.problem.dto.TestCaseResponse;
import vn.thanhtuanle.problem.dto.TestCaseSummary;
import vn.thanhtuanle.problem.dto.UpdateTestCasePointsRequest;
import vn.thanhtuanle.problem.dto.UpdateTestCaseSampleRequest;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping(Routes.PROBLEM_TEST_CASES)
@RequiredArgsConstructor
@Slf4j
public class TestCaseController {

    private final TestCaseService testCaseService;

    @GetMapping
    @Operation(summary = "List a problem's test cases with sizes and previews (admin only)")
    @PreAuthorize("hasAuthority('problem:update')")
    public ApiResponse<List<TestCaseSummary>> listTestCases(@PathVariable String slug) {
        log.info("Start list test cases: slug={}", slug);
        return ApiResponse.success(testCaseService.listTestCases(slug));
    }

    @GetMapping("/{testCaseId}")
    @Operation(summary = "Read one test case with its full input and output (admin only)")
    @PreAuthorize("hasAuthority('problem:update')")
    public ApiResponse<TestCaseResponse> getTestCase(@PathVariable String slug, @PathVariable UUID testCaseId) {
        log.info("Start get test case: slug={}, id={}", slug, testCaseId);
        return ApiResponse.success(testCaseService.getTestCase(slug, testCaseId));
    }

    @PutMapping(path = "/{testCaseId}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Replace a test case's input and output, keeping its name and visibility (admin only)")
    @PreAuthorize("hasAuthority('problem:update')")
    public ApiResponse<TestCaseSummary> updateTestCase(
            @PathVariable String slug,
            @PathVariable UUID testCaseId,
            @RequestPart("input") MultipartFile input,
            @RequestPart("output") MultipartFile output) throws IOException {
        log.info("Start update test case: slug={}, id={}", slug, testCaseId);
        return ApiResponse.success(testCaseService.updateTestCase(slug, testCaseId, input, output));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Add a single test case (input + output files) to a problem (admin only)")
    @PreAuthorize("hasAuthority('problem:update')")
    public ApiResponse<TestCaseSummary> addTestCase(
            @PathVariable String slug,
            @RequestPart("input") MultipartFile input,
            @RequestPart("output") MultipartFile output) throws IOException {
        log.info("Start add test case: slug={}", slug);
        return ApiResponse.created(testCaseService.addTestCase(slug, input, output));
    }

    @PostMapping(path = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Import test cases from a ZIP into a problem, appended after existing (admin only)")
    @PreAuthorize("hasAuthority('problem:update')")
    public ApiResponse<List<TestCaseSummary>> importTestCases(
            @PathVariable String slug,
            @RequestPart(AppProperties.REQUEST_PART_FILE) MultipartFile file) throws IOException {
        log.info("Start import test cases: slug={}", slug);
        return ApiResponse.created(testCaseService.importTestCases(slug, file));
    }

    @DeleteMapping("/{testCaseId}")
    @Operation(summary = "Delete a test case from a problem (admin only)")
    @PreAuthorize("hasAuthority('problem:update')")
    public ApiResponse<Void> deleteTestCase(
            @PathVariable String slug,
            @PathVariable UUID testCaseId) {
        log.info("Start delete test case: slug={}, id={}", slug, testCaseId);
        testCaseService.deleteTestCase(slug, testCaseId);
        return ApiResponse.success();
    }

    @PutMapping("/points")
    @Operation(summary = "Set the points and subtasks of a problem's test cases, all in one save (admin only)")
    @PreAuthorize("hasAuthority('problem:update')")
    public ApiResponse<Void> setPoints(@PathVariable String slug, @Valid @RequestBody UpdateTestCasePointsRequest body) {
        log.info("Start set test case points: slug={}, count={}", slug, body.testCases().size());
        testCaseService.setPoints(slug, body.testCases());
        return ApiResponse.success();
    }

    @PatchMapping("/{testCaseId}")
    @Operation(summary = "Mark a test case as sample (visible) or hidden")
    @PreAuthorize("hasAuthority('problem:update')")
    public ApiResponse<TestCaseSummary> setSample(
            @PathVariable String slug,
            @PathVariable UUID testCaseId,
            @Valid @RequestBody UpdateTestCaseSampleRequest body) {
        log.info("Start set test case sample: slug={}, id={}, sample={}", slug, testCaseId, body.getSample());
        return ApiResponse.success(testCaseService.setSample(slug, testCaseId, body.getSample()));
    }
}
