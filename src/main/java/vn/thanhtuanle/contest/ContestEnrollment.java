package vn.thanhtuanle.contest;

/**
 * Who may take part in a contest while it runs (contest enrollment design §4.2): everyone signed in ({@link #OPEN}),
 * or only the users who registered first. After the end an OPEN or REQUIRED contest is an archive for everyone; a private
 * one ({@link #PASSWORD}, {@link #INVITE}) stays with its members, scoreboard and description included.
 */
public enum ContestEnrollment {
    OPEN,
    /** Anyone may register. */
    REQUIRED,
    /** Registering takes the contest's password. Strangers see its title and times only. */
    PASSWORD,
    /** Only an admin registers users. Strangers do not see that the contest exists. */
    INVITE;

    public boolean needsRegistration() {
        return this != OPEN;
    }

    public boolean isPrivate() {
        return this == PASSWORD || this == INVITE;
    }
}
