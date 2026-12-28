package vn.thanhtuanle.contest;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import vn.thanhtuanle.common.security.Authorities;
import vn.thanhtuanle.oj.common.security.OjJwtDecoders;

import java.util.Optional;
import java.util.UUID;

/** Who calls a contest endpoint. */
public final class ContestCaller {

    /** Who sees DRAFT contests; with problem:update too, also their problems, and problems before the start. */
    static final String EDITOR_AUTHORITY = "contest:update";

    private ContestCaller() {
    }

    public static boolean isEditor() {
        return Authorities.has(EDITOR_AUTHORITY);
    }

    /**
     * The signed-in caller, from the access token only. A request without a usable token (none, or expired: the JWT
     * filter is lenient), or a token without a uid, is anonymous here, where {@code CurrentUser.id()} would throw.
     */
    public static Optional<UUID> viewer() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken token) {
            return Optional.ofNullable(token.getToken().getClaimAsString(OjJwtDecoders.UID_CLAIM)).map(UUID::fromString);
        }
        return Optional.empty();
    }
}
