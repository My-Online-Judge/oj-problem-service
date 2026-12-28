package vn.thanhtuanle.contest.dto;

import jakarta.validation.constraints.Size;

/** What registering takes besides being signed in: the password of a PASSWORD contest. */
public record EnrollRequest(@Size(max = 64, message = "Password must be at most 64 characters") String password) {

    @Override
    public String toString() {
        return "EnrollRequest[]";
    }
}
