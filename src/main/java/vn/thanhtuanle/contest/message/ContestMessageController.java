package vn.thanhtuanle.contest.message;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.thanhtuanle.common.constant.Routes;
import vn.thanhtuanle.contest.ContestCaller;
import vn.thanhtuanle.contest.message.MessageRequests.Answer;
import vn.thanhtuanle.contest.message.MessageRequests.NewAnnouncement;
import vn.thanhtuanle.contest.message.MessageRequests.NewQuestion;
import vn.thanhtuanle.oj.common.web.payload.ApiResponse;

import java.util.UUID;

/** Announcements and questions of a contest. The portal polls the one read. */
@RestController
@RequestMapping(Routes.CONTESTS + "/{slug}")
@RequiredArgsConstructor
class ContestMessageController {

    private final ContestMessageService messages;

    @GetMapping("/messages")
    @Operation(summary = "The announcements, and the questions the caller may read: their own and the published ones")
    public ApiResponse<ContestMessages> list(@PathVariable String slug) {
        return ApiResponse.success(messages.list(slug, ContestCaller.isEditor(), ContestCaller.viewer()));
    }

    @PostMapping("/announcements")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Tell every contestant something (contest managers)")
    @PreAuthorize("hasAuthority('contest:update')")
    public ApiResponse<Void> announce(@PathVariable String slug, @Valid @RequestBody NewAnnouncement request) {
        messages.announce(slug, request.body(), ContestCaller.viewer().orElseThrow());
        return ApiResponse.created(null);
    }

    @DeleteMapping("/announcements/{id}")
    @Operation(summary = "Remove an announcement (contest managers)")
    @PreAuthorize("hasAuthority('contest:update')")
    public ApiResponse<Void> removeAnnouncement(@PathVariable String slug, @PathVariable UUID id) {
        messages.removeAnnouncement(slug, id);
        return ApiResponse.success();
    }

    @PostMapping("/questions")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Ask the organisers, while the contest runs")
    @PreAuthorize("isAuthenticated()")
    public ApiResponse<Void> ask(@PathVariable String slug, @Valid @RequestBody NewQuestion request) {
        messages.ask(slug, request.problemLabel(), request.body(), ContestCaller.isEditor(),
                ContestCaller.viewer().orElseThrow());
        return ApiResponse.created(null);
    }

    @PutMapping("/questions/{id}/answer")
    @Operation(summary = "Answer a question, to its asker or to everyone (contest managers)")
    @PreAuthorize("hasAuthority('contest:update')")
    public ApiResponse<Void> answer(@PathVariable String slug, @PathVariable UUID id,
            @Valid @RequestBody Answer request) {
        messages.answer(slug, id, request.answer(), request.published(), ContestCaller.viewer().orElseThrow());
        return ApiResponse.success();
    }
}
