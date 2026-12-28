package vn.thanhtuanle.contest.enrollment;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import vn.thanhtuanle.common.exception.ErrorCode;
import vn.thanhtuanle.contest.Contest;
import vn.thanhtuanle.contest.ContestEnrollment;
import vn.thanhtuanle.contest.ContestPhase;
import vn.thanhtuanle.contest.ContestRepository;
import vn.thanhtuanle.contest.ContestStatus;
import vn.thanhtuanle.contest.dto.EnrollmentRow;
import vn.thanhtuanle.contest.dto.EnrollmentState;
import vn.thanhtuanle.contest.dto.InviteResult;
import vn.thanhtuanle.contest.dto.ScoreboardUser;
import vn.thanhtuanle.oj.common.identity.IdentityUnavailableException;
import vn.thanhtuanle.oj.common.identity.PublicUser;
import vn.thanhtuanle.oj.common.identity.PublicUserClient;
import vn.thanhtuanle.oj.common.web.error.AppException;
import vn.thanhtuanle.oj.common.web.error.ResourceNotFoundException;
import vn.thanhtuanle.oj.common.web.payload.PageResponse;
import vn.thanhtuanle.oj.common.web.payload.PageSizes;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Registration for contests that require it (contest enrollment design §4.2–§4.3). A user registers from publish
 * until the contest ends and may withdraw before the start; an admin removes anyone at any time. Whether a viewer may
 * see a contest's problems ({@link #maySeeProblems}) is decided here, and the gRPC judge-spec check asks
 * {@link #isEnrolled} before letting a submission into a contest. So is who may see a private contest at all
 * ({@link #requireVisible}, {@link #requireAccess}).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class EnrollmentService {

    private final ContestRepository contests;
    private final EnrollmentRepository enrollments;
    private final PublicUserClient publicUsers;
    private final PlatformTransactionManager transactionManager;
    private final Clock clock;
    private final ContestPasswords passwords;

    /** Without a password. */
    @Transactional
    public EnrollmentState enroll(String slug, UUID userId, boolean editor) {
        return enroll(slug, userId, editor, null);
    }

    /**
     * Registers the caller: idempotent. 404 for an unknown contest (a DRAFT, for a non-editor). A PASSWORD contest
     * takes its password. A refusal still commits: it is thrown before the registration, and the counted wrong
     * password must stay.
     */
    @Transactional(noRollbackFor = AppException.class)
    public EnrollmentState enroll(String slug, UUID userId, boolean editor, String password) {
        Contest contest = requireVisible(slug, editor, Optional.of(userId));
        requireRegistrable(contest);
        if (contest.getStatus() != ContestStatus.PUBLISHED || phase(contest) == ContestPhase.ENDED) {
            throw new AppException(ErrorCode.ENROLLMENT_CLOSED);
        }
        if (contest.getEnrollment().isPrivate() && !isEnrolled(contest.getId(), userId)) {
            if (contest.getEnrollment() == ContestEnrollment.INVITE) {
                throw new AppException(ErrorCode.ENROLLMENT_BY_INVITATION);
            }
            passwords.check(contest, userId, password);
        }
        if (enrollments.insertIfAbsent(contest.getId(), userId, clock.instant()) > 0) {
            log.info("User {} registered for contest {}", userId, slug);
        }
        return new EnrollmentState(true, count(contest));
    }

    /** Withdraws the caller: idempotent, and only before the start (the clock is running for everyone after it). */
    @Transactional
    public EnrollmentState withdraw(String slug, UUID userId, boolean editor) {
        Contest contest = requireVisible(slug, editor, Optional.of(userId));
        requireRegistrable(contest);
        if (contest.getEnrollment() == ContestEnrollment.INVITE) {
            throw new AppException(ErrorCode.ENROLLMENT_BY_INVITATION);
        }
        if (contest.getStatus() != ContestStatus.PUBLISHED || phase(contest) != ContestPhase.UPCOMING) {
            throw new AppException(ErrorCode.ENROLLMENT_CLOSED);
        }
        if (enrollments.deleteByContestAndUser(contest.getId(), userId) > 0) {
            log.info("User {} withdrew from contest {}", userId, slug);
        }
        return new EnrollmentState(false, count(contest));
    }

    /** An admin removes a participant, at any phase: their score rows stay, they cannot submit any more. Idempotent. */
    @Transactional
    public void remove(String slug, UUID userId) {
        Contest contest = contests.findBySlug(slug).orElseThrow(() -> notFound(slug));
        if (enrollments.deleteByContestAndUser(contest.getId(), userId) > 0) {
            log.info("User {} removed from contest {} by an admin", userId, slug);
        }
    }

    /**
     * An admin registers these users, at any phase: all of them, or none when a username is unknown (400). Users
     * registered already stay. Not transactional as a whole, for the reason {@link #participants} gives.
     */
    public InviteResult invite(String slug, List<String> usernames) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.executeWithoutResult(s -> requireRegistrable(contests.findBySlug(slug).orElseThrow(() -> notFound(slug))));
        Set<UUID> userIds = new LinkedHashSet<>();
        Set<String> unknown = new LinkedHashSet<>();
        for (String username : new LinkedHashSet<>(usernames)) {
            // shortcut: one (cached) call a name, at most 100; ask identity for them together if invites get slow
            profile(username).ifPresentOrElse(u -> userIds.add(u.id()), () -> unknown.add(username));
        }
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("Unknown username: " + String.join(", ", unknown));
        }
        return tx.execute(s -> {
            Contest contest = contests.findBySlug(slug).orElseThrow(() -> notFound(slug));
            Instant now = clock.instant();
            int added = userIds.stream().mapToInt(id -> enrollments.insertIfAbsent(contest.getId(), id, now)).sum();
            log.info("{} users added to contest {} by an admin", added, slug);
            return new InviteResult(added, userIds.size() - added);
        });
    }

    private Optional<PublicUser> profile(String username) {
        try {
            return publicUsers.byUsername(username);
        } catch (IdentityUnavailableException e) {
            log.warn("Invite refused, identity is unavailable: {}", e.toString());
            throw new AppException(ErrorCode.IDENTITY_UNAVAILABLE);
        }
    }

    /**
     * The registered users of a contest, newest first, a page at a time (at most {@code PageSizes} a page); with
     * {@code q}, the ones whose username or name contains it, ignoring case. Not transactional as a whole: the rows
     * are read in one short read-only transaction and identity is asked for the usernames after it
     * ({@link PublicUserClient} caches them and answers what it can when identity is down: such a user is listed with
     * a null username).
     */
    public PageResponse<EnrollmentRow> participants(String slug, int page, int size, String q) {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        int capped = PageSizes.cap(size);
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) {
            Page<Enrollment> found = readOnly.execute(tx -> {
                Contest contest = contests.findBySlug(slug).orElseThrow(() -> notFound(slug));
                return enrollments.findByKeyContestIdOrderByEnrolledAtDesc(contest.getId(), PageRequest.of(page, capped));
            });
            Map<UUID, PublicUser> users = resolve(found.getContent());
            return PageResponse.of(found.map(e -> row(e, users)));
        }
        // A search spans the whole list: resolve every row, keep the matches, then page them.
        List<Enrollment> all = readOnly.execute(tx -> {
            Contest contest = contests.findBySlug(slug).orElseThrow(() -> notFound(slug));
            return enrollments.findByKeyContestIdOrderByEnrolledAtDesc(contest.getId());
        });
        Map<UUID, PublicUser> users = resolve(all);
        List<EnrollmentRow> matches = all.stream().map(e -> row(e, users)).filter(r -> matches(r, needle)).toList();
        int from = Math.min(page * capped, matches.size());
        int to = Math.min(from + capped, matches.size());
        int totalPages = (int) Math.ceil(matches.size() / (double) capped);
        return PageResponse.<EnrollmentRow>builder()
                .data(matches.subList(from, to))
                .page(page).size(capped).totalElements(matches.size()).totalPages(totalPages)
                .hasPrev(page > 0).hasNext(to < matches.size())
                .build();
    }

    @Transactional(readOnly = true)
    public boolean isEnrolled(UUID contestId, UUID userId) {
        return enrollments.existsByKeyContestIdAndKeyUserId(contestId, userId);
    }

    /**
     * Whether a viewer may see (and open) a contest's problems once it has started: an editor always; everyone once
     * it has ended, unless it is private; everyone signed in while an OPEN one runs; registered users otherwise.
     */
    @Transactional(readOnly = true)
    public boolean maySeeProblems(Contest contest, Optional<UUID> viewer, boolean editor) {
        boolean archived = phase(contest) == ContestPhase.ENDED && !contest.getEnrollment().isPrivate();
        return editor || archived || !contest.getEnrollment().needsRegistration() || isMember(contest, viewer);
    }

    /** Whether the viewer may see more of the contest than its title and times: anyone, unless it is private. */
    @Transactional(readOnly = true)
    public boolean mayEnter(Contest contest, Optional<UUID> viewer, boolean editor) {
        return editor || !contest.getEnrollment().isPrivate() || isMember(contest, viewer);
    }

    /** The contest, or a 404: unknown, a DRAFT for a non-editor, or an INVITE contest for a stranger. */
    @Transactional(readOnly = true)
    public Contest requireVisible(String slug, boolean editor, Optional<UUID> viewer) {
        return contests.findBySlug(slug)
                .filter(c -> editor || c.getStatus() != ContestStatus.DRAFT)
                .filter(c -> c.getEnrollment() != ContestEnrollment.INVITE || mayEnter(c, viewer, editor))
                .orElseThrow(() -> notFound(slug));
    }

    /** As {@link #requireVisible}; a stranger to a PASSWORD contest is refused with a 403. */
    @Transactional(readOnly = true)
    public Contest requireAccess(String slug, boolean editor, Optional<UUID> viewer) {
        Contest contest = requireVisible(slug, editor, viewer);
        if (!mayEnter(contest, viewer, editor)) {
            throw new AppException(ErrorCode.CONTEST_MEMBERS_ONLY);
        }
        return contest;
    }

    private boolean isMember(Contest contest, Optional<UUID> viewer) {
        return viewer.map(u -> isEnrolled(contest.getId(), u)).orElse(false);
    }

    /** The registered users of a contest (the scoreboard lists all of them for a REQUIRED contest). */
    @Transactional(readOnly = true)
    public Set<UUID> registeredUsers(UUID contestId) {
        return enrollments.userIdsOf(contestId);
    }

    private static void requireRegistrable(Contest contest) {
        if (!contest.getEnrollment().needsRegistration()) {
            throw new AppException(ErrorCode.ENROLLMENT_NOT_REQUIRED);
        }
    }

    private int count(Contest contest) {
        return (int) enrollments.countByKeyContestId(contest.getId());
    }

    private ContestPhase phase(Contest contest) {
        return ContestPhase.of(contest.getStartsAt(), contest.getEndsAt(), clock.instant());
    }

    private Map<UUID, PublicUser> resolve(List<Enrollment> rows) {
        if (rows.isEmpty()) {
            return Map.of();
        }
        return publicUsers.byIds(rows.stream().map(e -> e.getKey().getUserId()).collect(Collectors.toSet()));
    }

    private static EnrollmentRow row(Enrollment e, Map<UUID, PublicUser> users) {
        UUID id = e.getKey().getUserId();
        PublicUser user = users.get(id);
        return new EnrollmentRow(new ScoreboardUser(id, user == null ? null : user.username(),
                user == null ? null : user.name()), e.getEnrolledAt());
    }

    private static boolean matches(EnrollmentRow row, String needle) {
        return contains(row.user().username(), needle) || contains(row.user().name(), needle);
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static ResourceNotFoundException notFound(String slug) {
        return new ResourceNotFoundException("Contest not found: " + slug);
    }

    /** Package-private for ContestService: the instant the rules are judged at. */
    Instant now() {
        return clock.instant();
    }
}
