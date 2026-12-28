package vn.thanhtuanle.contest.message;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import vn.thanhtuanle.common.exception.ErrorCode;
import vn.thanhtuanle.contest.Contest;
import vn.thanhtuanle.contest.ContestPhase;
import vn.thanhtuanle.contest.ContestStatus;
import vn.thanhtuanle.contest.dto.ScoreboardUser;
import vn.thanhtuanle.contest.enrollment.EnrollmentService;
import vn.thanhtuanle.contest.message.ContestMessageRepository.QuestionRow;
import vn.thanhtuanle.contest.message.ContestMessages.Announcement;
import vn.thanhtuanle.contest.message.ContestMessages.Question;
import vn.thanhtuanle.oj.common.identity.PublicUser;
import vn.thanhtuanle.oj.common.identity.PublicUserClient;
import vn.thanhtuanle.oj.common.web.error.AppException;
import vn.thanhtuanle.oj.common.web.error.ResourceNotFoundException;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * A contest's announcements, and the questions its contestants ask while it runs. Announcements are for everyone who
 * may enter the contest. Questions can quote a problem, so they are for those who may see its problems: their own, and
 * the published ones without the asker. An editor ({@code contest:update}) reads and answers all of them.
 */
@Service
@RequiredArgsConstructor
class ContestMessageService {

    static final int MAX_OPEN_QUESTIONS = 5;
    /** Asked nothing: stands in for an anonymous viewer in a query. */
    private static final UUID NOBODY = new UUID(0, 0);

    private final ContestMessageRepository messages;
    private final EnrollmentService access;
    private final PublicUserClient publicUsers;
    private final PlatformTransactionManager transactionManager;
    private final Clock clock;

    private record Found(List<Announcement> announcements, List<QuestionRow> questions, boolean canAsk) {
    }

    /** Not transactional as a whole: identity is asked for the names after the read (see ScoreboardService). */
    ContestMessages list(String slug, boolean editor, Optional<UUID> viewer) {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);
        Found found = readOnly.execute(tx -> read(slug, editor, viewer));
        Map<UUID, PublicUser> askers = editor && !found.questions().isEmpty()
                ? publicUsers.byIds(found.questions().stream().map(QuestionRow::userId).collect(Collectors.toSet()))
                : Map.of();
        return new ContestMessages(found.announcements(), found.questions().stream()
                .map(q -> question(q, viewer, editor ? asker(q.userId(), askers) : null)).toList(), found.canAsk());
    }

    private Found read(String slug, boolean editor, Optional<UUID> viewer) {
        Contest contest = access.requireAccess(slug, editor, viewer);
        List<QuestionRow> questions = List.of();
        if (editor) {
            questions = messages.everyQuestion(contest.getId());
        } else if (access.maySeeProblems(contest, viewer, false)) {
            questions = messages.questionsFor(contest.getId(), viewer.orElse(NOBODY));
        }
        return new Found(messages.announcements(contest.getId()), questions,
                viewer.isPresent() && mayAsk(contest, viewer));
    }

    @Transactional
    void announce(String slug, String body, UUID by) {
        messages.addAnnouncement(contestId(slug), body.strip(), clock.instant(), by);
    }

    /** Idempotent. */
    @Transactional
    void removeAnnouncement(String slug, UUID id) {
        messages.deleteAnnouncement(contestId(slug), id);
    }

    @Transactional
    void ask(String slug, String problemLabel, String body, boolean editor, UUID userId) {
        Contest contest = access.requireAccess(slug, editor, Optional.of(userId));
        if (!mayAsk(contest, Optional.of(userId))) {
            throw new AppException(ErrorCode.QUESTIONS_CLOSED);
        }
        if (problemLabel != null && contest.getProblems().stream()
                .noneMatch(p -> problemLabel.equals(String.valueOf(p.getLabel())))) {
            throw new IllegalArgumentException("Unknown problem: " + problemLabel);
        }
        messages.lockAsker(contest.getId(), userId);
        if (messages.addQuestion(contest.getId(), userId, problemLabel, body.strip(), clock.instant(),
                MAX_OPEN_QUESTIONS) == 0) {
            throw new AppException(ErrorCode.TOO_MANY_OPEN_QUESTIONS);
        }
    }

    /** Answers, or changes the answer given before, at any phase. */
    @Transactional
    void answer(String slug, UUID questionId, String answer, boolean published, UUID by) {
        if (messages.answer(contestId(slug), questionId, answer.strip(), published, clock.instant(), by) == 0) {
            throw new ResourceNotFoundException("Question not found: " + questionId);
        }
    }

    private boolean mayAsk(Contest contest, Optional<UUID> viewer) {
        return contest.getStatus() == ContestStatus.PUBLISHED
                && ContestPhase.of(contest.getStartsAt(), contest.getEndsAt(), clock.instant()) == ContestPhase.RUNNING
                && access.maySeeProblems(contest, viewer, false);
    }

    private UUID contestId(String slug) {
        return access.requireVisible(slug, true, Optional.empty()).getId();
    }

    private static ScoreboardUser asker(UUID id, Map<UUID, PublicUser> askers) {
        PublicUser user = askers.get(id);
        return new ScoreboardUser(id, user == null ? null : user.username(), user == null ? null : user.name());
    }

    private static Question question(QuestionRow q, Optional<UUID> viewer, ScoreboardUser askedBy) {
        return new Question(q.id(), q.problemLabel(), q.body(), q.askedAt(), q.answer(), q.answeredAt(), q.published(),
                viewer.filter(q.userId()::equals).isPresent(), askedBy);
    }
}
