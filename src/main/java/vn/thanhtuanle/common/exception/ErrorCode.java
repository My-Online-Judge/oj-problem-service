package vn.thanhtuanle.common.exception;

import lombok.Getter;
import vn.thanhtuanle.oj.common.web.error.ErrorCodeSpec;
import org.springframework.http.HttpStatus;

@Getter
public enum ErrorCode implements ErrorCodeSpec {
    ACCESS_DENIED("Access denied", HttpStatus.FORBIDDEN),
    CONTEST_STARTED("This contest has started: its problems and start time are locked and it cannot be deleted", HttpStatus.CONFLICT),
    /** Scores count minutes from the start: once a contest has any, its start stays, whatever its status. */
    CONTEST_HAS_SCORES("This contest has scores: its start time is locked", HttpStatus.CONFLICT),
    /** Without problem:update: a contest holding INACTIVE problems decides when they go public, so it is not moved. */
    CONTEST_HOLDS_INACTIVE_PROBLEMS("This contest holds problems that are not public yet: only a problem editor can publish it or move its start earlier", HttpStatus.FORBIDDEN),
    // Registration (contest enrollment design §4.3).
    ENROLLMENT_NOT_REQUIRED("This contest is open to everyone", HttpStatus.CONFLICT),
    ENROLLMENT_CLOSED("Registration for this contest is closed", HttpStatus.CONFLICT),
    /** An INVITE contest: only an admin adds or removes its users. */
    ENROLLMENT_BY_INVITATION("This contest is by invitation: ask an admin to add or remove you", HttpStatus.CONFLICT),
    CONTEST_PASSWORD_WRONG("Wrong contest password", HttpStatus.FORBIDDEN),
    CONTEST_PASSWORD_LOCKED("Too many wrong passwords for this contest. Try again later", HttpStatus.TOO_MANY_REQUESTS),
    CONTEST_MEMBERS_ONLY("This contest is private: join it first", HttpStatus.FORBIDDEN),
    IDENTITY_UNAVAILABLE("User accounts are unavailable, try again in a moment", HttpStatus.SERVICE_UNAVAILABLE),
    // Scoreboard freeze.
    CONTEST_FREEZE_LOCKED("The scoreboard freeze can no longer change: it has begun or the contest has ended", HttpStatus.CONFLICT),
    CONTEST_NOT_FROZEN("This contest has no scoreboard freeze", HttpStatus.CONFLICT),
    CONTEST_NOT_ENDED("The scoreboard can be revealed once the contest has ended", HttpStatus.CONFLICT),
    VIRTUAL_CONTEST_CLOSED("A virtual contest can start once the contest has ended and its scoreboard is final", HttpStatus.CONFLICT),
    VIRTUAL_CONTEST_NOT_STARTED("You have no virtual run of this contest", HttpStatus.NOT_FOUND),
    // Announcements and questions.
    QUESTIONS_CLOSED("Questions are open while the contest runs, to its contestants", HttpStatus.CONFLICT),
    TOO_MANY_OPEN_QUESTIONS("You have 5 questions waiting for an answer already", HttpStatus.CONFLICT),
    UNCATEGORIZED_EXCEPTION("Uncategorized error", HttpStatus.INTERNAL_SERVER_ERROR);

    private final String message;
    private final HttpStatus statusCode;

    ErrorCode(String message, HttpStatus statusCode) {
        this.message = message;
        this.statusCode = statusCode;
    }
}
