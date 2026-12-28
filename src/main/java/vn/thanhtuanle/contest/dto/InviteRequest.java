package vn.thanhtuanle.contest.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/** The usernames an admin adds to a contest. */
public record InviteRequest(
        @NotNull(message = "Usernames are required")
        @Size(min = 1, max = 100, message = "Add 1 to 100 users at a time")
        List<@NotNull(message = "A username is empty")
             @Pattern(regexp = "[^\\s/\\\\;%?#]{1,64}", message = "A username is empty, too long or has a space or a / in it")
             String> usernames) {
}
