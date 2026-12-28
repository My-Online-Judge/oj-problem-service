package vn.thanhtuanle.contest.dto;

import vn.thanhtuanle.contest.ContestEnrollment;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import vn.thanhtuanle.contest.ContestStatus;

import java.time.Instant;
import java.util.List;

/**
 * A contest to create or update. {@code slug} is required on create (the {@link OnCreate} group) and ignored on
 * update. {@code problemSlugs} is required on create; on update it may be left out (null), which keeps the list as
 * it is, because a caller without {@code problem:update} does not see an upcoming contest's problems to send them
 * back. The problems get their labels from their order: A, B, C …
 */
public record ContestRequest(
        @NotNull(groups = OnCreate.class, message = "Slug is required")
        @Pattern(groups = OnCreate.class, regexp = "^[a-z0-9-]{3,64}$",
                message = "Slug must be 3 to 64 lowercase letters, digits or hyphens")
        String slug,
        @NotBlank(message = "Title is required") @Size(max = 255, message = "Title must be at most 255 characters")
        String title,
        @Size(max = 65536, message = "Description must be at most 65536 characters")
        String description,
        @NotNull(message = "Start time is required") Instant startsAt,
        @NotNull(message = "End time is required") Instant endsAt,
        @NotNull(message = "Status is required") ContestStatus status,
        @NotNull(groups = OnCreate.class, message = "Problems are required")
        @Size(min = 1, max = 26, message = "A contest has 1 to 26 problems")
        List<String> problemSlugs,
        /** Who may take part (contest enrollment design §4): required on create; left out on update, the kind stays. */
        @NotNull(groups = OnCreate.class, message = "Registration kind is required")
        ContestEnrollment enrollment,
        /** For a PASSWORD contest: needed when it becomes one; left out later, the password stays. */
        @Pattern(regexp = "[ -~]{4,64}", message = "Password must be 4 to 64 letters, digits or symbols without accents")
        String password,
        /** The scoreboard freezes this long before the end; 0 is never. Left out on update, it stays as it is. */
        @PositiveOrZero(message = "Freeze minutes must not be negative")
        Integer freezeMinutes) {

    /** Without a password or a freeze. */
    public ContestRequest(String slug, String title, String description, Instant startsAt, Instant endsAt,
            ContestStatus status, List<String> problemSlugs, ContestEnrollment enrollment) {
        this(slug, title, description, startsAt, endsAt, status, problemSlugs, enrollment, null, null);
    }

    /** Without the password: a record prints every component. */
    @Override
    public String toString() {
        return "ContestRequest[slug=" + slug + "]";
    }

    /** The rules that apply on create only. */
    public interface OnCreate {
    }
}
