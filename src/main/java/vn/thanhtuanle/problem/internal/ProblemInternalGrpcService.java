package vn.thanhtuanle.problem.internal;

import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import vn.thanhtuanle.contest.ContestService;
import vn.thanhtuanle.contest.enrollment.EnrollmentService;
import vn.thanhtuanle.contest.virtual.VirtualRunService;
import vn.thanhtuanle.oj.common.grpc.ProblemRpcReasons;
import vn.thanhtuanle.oj.common.grpc.problem.v1.GetJudgeSpecRequest;
import vn.thanhtuanle.oj.common.grpc.problem.v1.GetSampleTestCasesRequest;
import vn.thanhtuanle.oj.common.grpc.problem.v1.JudgeSpec;
import vn.thanhtuanle.oj.common.grpc.problem.v1.ListFrozenContestsRequest;
import vn.thanhtuanle.oj.common.grpc.problem.v1.ListFrozenContestsResponse;
import vn.thanhtuanle.oj.common.grpc.problem.v1.ListVisibleSlugsRequest;
import vn.thanhtuanle.oj.common.grpc.problem.v1.ListVisibleSlugsResponse;
import vn.thanhtuanle.oj.common.grpc.problem.v1.ProblemInternalGrpc;
import vn.thanhtuanle.oj.common.grpc.problem.v1.SampleTestCase;
import vn.thanhtuanle.oj.common.grpc.problem.v1.SampleTestCases;
import vn.thanhtuanle.problem.CheckerService;
import vn.thanhtuanle.testcase.TestCaseBundleException;
import vn.thanhtuanle.testcase.TestCaseBundleStore;

import java.util.Optional;
import java.util.UUID;

/**
 * The internal API the submission side calls (port 9090, oj-net only; GrpcServerConfig decides who may call).
 * Status codes are part of the contract: the caller's circuit breaker counts NOT_FOUND and FAILED_PRECONDITION
 * as answers, and retries only UNAVAILABLE. A contest submission that its contest cannot take is a FAILED_PRECONDITION
 * carrying {@link ProblemRpcReasons#contestNotRunning()}, so the caller tells it apart from a missing bundle. A problem
 * judged by a checker whose source is missing, or does not hash to the row's version, is a FAILED_PRECONDITION too.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProblemInternalGrpcService extends ProblemInternalGrpc.ProblemInternalImplBase {

    /** The most slugs one ListVisibleSlugs call may ask about. */
    static final int MAX_VISIBLE_SLUGS = 100;

    private final InternalProblemQueries queries;
    private final TestCaseBundleStore bundleStore;
    private final ContestService contests;
    private final EnrollmentService enrollments;
    private final VirtualRunService virtualRuns;

    @Override
    public void getJudgeSpec(GetJudgeSpecRequest request, StreamObserver<JudgeSpec> responseObserver) {
        String slug = request.getProblemSlug();
        // A named contest is checked first: the answer is the same whether or not the problem exists.
        Optional<UUID> contestId = Optional.empty();
        boolean virtual = false;
        if (!request.getContestSlug().isEmpty()) {
            contestId = contests.runningContestId(request.getContestSlug(), slug);
            // The submitter's virtual run of a finished contest: taken as practice, so the answer names no contest.
            virtual = contestId.isEmpty() && userId(request).filter(u ->
                    virtualRuns.takes(request.getContestSlug(), slug, u)).isPresent();
            if (contestId.isEmpty() && !virtual) {
                responseObserver.onError(Status.FAILED_PRECONDITION.withDescription("Contest is not running")
                        .asRuntimeException(ProblemRpcReasons.contestNotRunning()));
                return;
            }
            // A contest that requires registration takes only registered submitters (contest enrollment design
            // §4.4): no user (a rejudge never names one), an unknown id or a stranger is refused with its own reason.
            if (contestId.isPresent() && contests.requiresEnrollment(contestId.get())
                    && !enrolled(request, contestId.get())) {
                responseObserver.onError(Status.FAILED_PRECONDITION.withDescription("Not enrolled in contest")
                        .asRuntimeException(ProblemRpcReasons.notEnrolled()));
                return;
            }
        }
        Optional<InternalProblemQueries.ProblemLimits> problem = queries.liveProblem(slug);
        // An INACTIVE problem is served to its editors and rejudges (allow_inactive), and inside its running contest or a virtual
        // run of it.
        if (problem.isEmpty() || (!problem.get().active() && !request.getAllowInactive() && contestId.isEmpty()
                && !virtual)) {
            responseObserver.onError(Status.NOT_FOUND.withDescription("Problem not found: " + slug).asRuntimeException());
            return;
        }
        Optional<String> version;
        try {
            version = bundleStore.findCurrentVersion(slug);
        } catch (TestCaseBundleException e) {
            log.warn("Test-case storage unreadable while serving the judge spec of {}: {}", slug, e.getMessage());
            responseObserver.onError(Status.UNAVAILABLE.withDescription("Test-case storage unavailable").asRuntimeException());
            return;
        }
        if (version.isEmpty()) {
            responseObserver.onError(Status.FAILED_PRECONDITION
                    .withDescription("No test-case bundle published for problem: " + slug).asRuntimeException());
            return;
        }
        InternalProblemQueries.ProblemLimits p = problem.get();
        JudgeSpec.Builder spec = JudgeSpec.newBuilder()
                .setProblemId(p.id().toString())
                .setProblemSlug(p.slug())
                .setTimeLimitMs(p.timeLimitMs())
                .setMemoryLimitMb(p.memoryLimitMb())
                .setTestCaseVersion(version.get());
        contestId.ifPresent(id -> spec.setContestId(id.toString()));
        if (p.spj()) {
            Optional<String> checker;
            try {
                checker = queries.checkerSource(slug, p.spjVersion());
            } catch (TestCaseBundleException e) {
                log.warn("Checker storage unreadable while serving the judge spec of {}: {}", slug, e.getMessage());
                responseObserver.onError(Status.UNAVAILABLE.withDescription("Test-case storage unavailable")
                        .asRuntimeException());
                return;
            }
            if (checker.isEmpty()) {
                responseObserver.onError(Status.FAILED_PRECONDITION
                        .withDescription("Checker source missing for problem: " + slug).asRuntimeException());
                return;
            }
            // The source is the one the row names (readSource checks its hash), and the version sent names it
            // exactly, as qduoj keeps each sandbox's compiled checker by version.
            spec.setSpjSource(checker.get()).setSpjVersion(p.spjVersion());
        }
        responseObserver.onNext(spec.build());
        responseObserver.onCompleted();
    }

    @Override
    public void getSampleTestCases(GetSampleTestCasesRequest request, StreamObserver<SampleTestCases> responseObserver) {
        UUID problemId;
        try {
            problemId = UUID.fromString(request.getProblemId());
        } catch (IllegalArgumentException e) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("problem_id is not a UUID: " + request.getProblemId()).asRuntimeException());
            return;
        }
        SampleTestCases.Builder cases = SampleTestCases.newBuilder();
        queries.sampleCases(problemId).forEach(c -> cases.addCases(SampleTestCase.newBuilder()
                .setName(c.name()).setInput(c.input()).setExpectedOutput(c.expectedOutput())));
        responseObserver.onNext(cases.build());
        responseObserver.onCompleted();
    }

    @Override
    public void listVisibleSlugs(ListVisibleSlugsRequest request,
                                 StreamObserver<ListVisibleSlugsResponse> responseObserver) {
        if (request.getSlugsCount() > MAX_VISIBLE_SLUGS) {
            responseObserver.onError(Status.INVALID_ARGUMENT
                    .withDescription("At most " + MAX_VISIBLE_SLUGS + " slugs per call").asRuntimeException());
            return;
        }
        responseObserver.onNext(ListVisibleSlugsResponse.newBuilder()
                .addAllSlugs(queries.visibleSlugs(request.getSlugsList())).build());
        responseObserver.onCompleted();
    }

    @Override
    public void listFrozenContests(ListFrozenContestsRequest request,
                                   StreamObserver<ListFrozenContestsResponse> responseObserver) {
        responseObserver.onNext(ListFrozenContestsResponse.newBuilder()
                .addAllContestIds(contests.frozenIds().stream().map(UUID::toString).toList()).build());
        responseObserver.onCompleted();
    }

    private boolean enrolled(GetJudgeSpecRequest request, UUID contestId) {
        return userId(request).filter(u -> enrollments.isEnrolled(contestId, u)).isPresent();
    }

    /** The submitter, or empty when the request names none or no UUID. */
    private static Optional<UUID> userId(GetJudgeSpecRequest request) {
        try {
            return Optional.of(UUID.fromString(request.getUserId()));
        } catch (IllegalArgumentException notAUuid) {
            return Optional.empty();
        }
    }
}
