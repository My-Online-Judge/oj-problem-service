package vn.thanhtuanle.contest;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.groups.Default;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.thanhtuanle.common.constant.Routes;
import vn.thanhtuanle.contest.enrollment.EnrollmentService;
import vn.thanhtuanle.contest.virtual.VirtualRun;
import vn.thanhtuanle.contest.virtual.VirtualRunService;
import vn.thanhtuanle.contest.dto.EnrollRequest;
import vn.thanhtuanle.contest.dto.EnrollmentRow;
import vn.thanhtuanle.contest.dto.EnrollmentState;
import vn.thanhtuanle.contest.dto.InviteRequest;
import vn.thanhtuanle.contest.dto.InviteResult;
import vn.thanhtuanle.contest.dto.ContestDetail;
import vn.thanhtuanle.contest.dto.ContestListResponse;
import vn.thanhtuanle.contest.dto.ContestRequest;
import vn.thanhtuanle.contest.dto.ContestSummary;
import vn.thanhtuanle.contest.dto.ScoreboardResponse;
import vn.thanhtuanle.oj.common.web.error.ResourceAlreadyExistException;
import vn.thanhtuanle.oj.common.web.payload.ApiResponse;
import vn.thanhtuanle.problem.ProblemAccess;
import vn.thanhtuanle.problem.dto.ProblemResponseDto;

import java.util.List;
import java.util.UUID;

import static vn.thanhtuanle.contest.ContestCaller.isEditor;
import static vn.thanhtuanle.contest.ContestCaller.viewer;

@RestController
@RequestMapping(Routes.CONTESTS)
@RequiredArgsConstructor
@Slf4j
public class ContestController {

    private final ContestService contests;
    private final ScoreboardService scoreboards;
    private final EnrollmentService enrollments;
    private final VirtualRunService virtualRuns;

    @GetMapping
    @Operation(summary = "Contests by phase: running, upcoming, past")
    public ApiResponse<ContestListResponse> list() {
        return ApiResponse.success(contests.list(isEditor(), viewer()));
    }

    @GetMapping("/all")
    @Operation(summary = "Every contest, DRAFT included, newest start first (contest managers)")
    @PreAuthorize("hasAnyAuthority('contest:create', 'contest:update', 'contest:delete')")
    public ApiResponse<List<ContestSummary>> all(@RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size, @RequestParam(required = false) String q) {
        return ApiResponse.success(contests.listAll(page, size, q));
    }

    @GetMapping("/{slug}")
    @Operation(summary = "A contest, with the caller's progress when signed in")
    public ApiResponse<ContestDetail> detail(@PathVariable String slug) {
        return ApiResponse.success(contests.detail(slug, isEditor(), ProblemAccess.callerMayEdit(), viewer()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a contest (admin only)")
    @PreAuthorize("hasAuthority('contest:create')")
    public ApiResponse<ContestDetail> create(
            @Validated({Default.class, ContestRequest.OnCreate.class}) @RequestBody ContestRequest request) {
        return ApiResponse.created(contests.create(request, ProblemAccess.callerMayEdit()));
    }

    @PutMapping("/{slug}")
    @Operation(summary = "Update a contest (admin only)")
    @PreAuthorize("hasAuthority('contest:update')")
    public ApiResponse<ContestDetail> update(@PathVariable String slug, @Valid @RequestBody ContestRequest request) {
        return ApiResponse.success(contests.update(slug, request, ProblemAccess.callerMayEdit()));
    }

    @DeleteMapping("/{slug}")
    @Operation(summary = "Delete a contest (admin only)")
    @PreAuthorize("hasAuthority('contest:delete')")
    public ApiResponse<Void> delete(@PathVariable String slug) {
        contests.delete(slug);
        return ApiResponse.success();
    }

    @GetMapping("/{slug}/problems/{label}")
    @Operation(summary = "A contest's problem by label, once the contest has started")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<ProblemResponseDto> problem(@PathVariable String slug, @PathVariable String label) {
        return ApiResponse.success(contests.problem(slug, label, isEditor() && ProblemAccess.callerMayEdit(), viewer()));
    }

    // ---- registration (contest enrollment design §4.3) ----------------------------------------------------------

    @PostMapping("/{slug}/enroll")
    @Operation(summary = "Register the caller for a contest that requires registration (idempotent)")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<EnrollmentState> enroll(@PathVariable String slug,
            @Valid @RequestBody(required = false) EnrollRequest request) {
        return ApiResponse.success(enrollments.enroll(slug, viewer().orElseThrow(), isEditor(),
                request == null ? null : request.password()));
    }

    @DeleteMapping("/{slug}/enroll")
    @Operation(summary = "Withdraw the caller's registration, before the start (idempotent)")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<EnrollmentState> withdraw(@PathVariable String slug) {
        return ApiResponse.success(enrollments.withdraw(slug, viewer().orElseThrow(), isEditor()));
    }

    @GetMapping("/{slug}/enrollments")
    @Operation(summary = "The registered users, newest first; q matches a username or name (contest managers)")
    @PreAuthorize("hasAuthority('contest:update')")
    public ApiResponse<List<EnrollmentRow>> participants(@PathVariable String slug,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String q) {
        return ApiResponse.success(enrollments.participants(slug, page, size, q));
    }

    @PostMapping("/{slug}/enrollments")
    @Operation(summary = "Register users by username: all of them or none (contest managers)")
    @PreAuthorize("hasAuthority('contest:update')")
    public ApiResponse<InviteResult> invite(@PathVariable String slug, @Valid @RequestBody InviteRequest request) {
        return ApiResponse.success(enrollments.invite(slug, request.usernames()));
    }

    @DeleteMapping("/{slug}/enrollments/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Remove a registered user from a contest (contest managers)")
    @PreAuthorize("hasAuthority('contest:update')")
    public void removeParticipant(@PathVariable String slug, @PathVariable UUID userId) {
        enrollments.remove(slug, userId);
    }

    @GetMapping("/{slug}/scoreboard")
    @Operation(summary = "The ICPC scoreboard: solved, then penalty (minutes + 20 per wrong try); no rows before the start")
    public ApiResponse<ScoreboardResponse> scoreboard(@PathVariable String slug) {
        return ApiResponse.success(scoreboards.scoreboard(slug, isEditor(), viewer()));
    }

    @PostMapping("/{slug}/virtual")
    @Operation(summary = "Start the caller's virtual contest, or answer the one going on (finished contests)")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<VirtualRun> startVirtual(@PathVariable String slug) {
        return ApiResponse.success(virtualRuns.start(slug, viewer().orElseThrow(), isEditor()));
    }

    @GetMapping("/{slug}/virtual/scoreboard")
    @Operation(summary = "The scoreboard as it stood this far into the contest, with the caller's virtual run on it")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<ScoreboardResponse> virtualScoreboard(@PathVariable String slug) {
        return ApiResponse.success(scoreboards.virtualScoreboard(slug, isEditor(), viewer().orElseThrow()));
    }

    @PostMapping("/{slug}/unfreeze")
    @Operation(summary = "Reveal the final scoreboard of a finished contest (contest managers)")
    @PreAuthorize("hasAuthority('contest:update')")
    public ApiResponse<Void> unfreeze(@PathVariable String slug) {
        contests.unfreeze(slug);
        return ApiResponse.success();
    }

    /** A taken slug is a conflict here; oj-common answers it with 400 everywhere else. */
    @ExceptionHandler(ResourceAlreadyExistException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ApiResponse<Void> handleSlugTaken(ResourceAlreadyExistException e) {
        log.warn("Contest create refused: {}", e.getMessage());
        return ApiResponse.error(HttpStatus.CONFLICT.value(), e.getMessage());
    }
}
