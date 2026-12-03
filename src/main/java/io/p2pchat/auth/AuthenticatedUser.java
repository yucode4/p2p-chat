package io.p2pchat.auth;

/** Security principal for a request carrying a valid session token. */
public record AuthenticatedUser(Long userId, String username, String tokenHash) {
}
