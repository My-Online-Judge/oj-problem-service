package vn.thanhtuanle.contest.message;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Bodies of the announcement and question writes. Texts are plain text. */
final class MessageRequests {

    /** Postgres stores no NUL character. */
    private static final String NO_NUL = "[^\\x00]*";

    private MessageRequests() {
    }

    record NewAnnouncement(
            @NotBlank(message = "Enter the announcement")
            @Size(max = 4000, message = "An announcement is at most 4000 characters")
            @Pattern(regexp = NO_NUL, message = "The text contains an invalid character") String body) {
    }

    record NewQuestion(
            @Pattern(regexp = "[A-Z]", message = "Unknown problem") String problemLabel,
            @NotBlank(message = "Enter your question")
            @Size(max = 2000, message = "A question is at most 2000 characters")
            @Pattern(regexp = NO_NUL, message = "The text contains an invalid character") String body) {
    }

    /** {@code published}: every contestant reads the question and the answer, without the asker's name. */
    record Answer(
            @NotBlank(message = "Enter the answer")
            @Size(max = 4000, message = "An answer is at most 4000 characters")
            @Pattern(regexp = NO_NUL, message = "The text contains an invalid character") String answer,
            boolean published) {
    }
}
