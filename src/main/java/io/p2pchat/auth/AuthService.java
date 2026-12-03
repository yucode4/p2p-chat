package io.p2pchat.auth;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import io.p2pchat.common.ApiException;
import io.p2pchat.config.P2pProperties;
import io.p2pchat.crypto.Crypto;

/**
 * Local account and session management. A node belongs to one participant, so exactly one
 * account can be registered; it is created on first run.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_.-]{3,32}");
    private static final int MIN_PASSWORD_LENGTH = 8;
    /** BCrypt only considers the first 72 bytes; reject longer input instead of truncating. */
    private static final int MAX_PASSWORD_BYTES = 72;

    private final UserAccountRepository users;
    private final SessionRepository sessions;
    private final PasswordEncoder passwordEncoder;
    private final P2pProperties properties;
    private final ApplicationEventPublisher events;
    private final SecureRandom random = new SecureRandom();
    /** Verified against when the username is unknown, so both cases cost one hash check. */
    private final String dummyHash;

    public AuthService(UserAccountRepository users, SessionRepository sessions, PasswordEncoder passwordEncoder,
                       P2pProperties properties, ApplicationEventPublisher events) {
        this.users = users;
        this.sessions = sessions;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
        this.events = events;
        this.dummyHash = passwordEncoder.encode("not-a-real-password");
        // A node always starts signed out: sessions from before a restart are not honoured, so a
        // node is never online on the strength of a login its owner has long since walked away from.
        sessions.deleteAllInBatch();
    }

    public record LoginResult(String token, Instant expiresAt) {
    }

    public boolean isRegistered() {
        return users.count() > 0;
    }

    public synchronized void register(String username, String password) {
        if (isRegistered()) {
            throw new ApiException(HttpStatus.CONFLICT, "this node already has an account");
        }
        if (username == null || !USERNAME.matcher(username).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "username must be 3-32 characters: letters, digits, '.', '_' or '-'");
        }
        if (password == null || password.length() < MIN_PASSWORD_LENGTH
                || password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "password must be 8-72 characters");
        }
        users.save(new UserAccount(username, passwordEncoder.encode(password)));
        log.info("Local account created");
    }

    public LoginResult login(String username, String password) {
        Optional<UserAccount> account = username == null ? Optional.empty() : users.findByUsername(username);
        boolean passwordUsable = password != null
                && password.getBytes(StandardCharsets.UTF_8).length <= MAX_PASSWORD_BYTES;
        String hash = account.map(UserAccount::getPasswordHash).orElse(dummyHash);
        boolean matches = passwordEncoder.matches(passwordUsable ? password : "", hash);
        if (account.isEmpty() || !passwordUsable || !matches) {
            log.warn("Failed login attempt");
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid username or password");
        }

        // One owner, one session: signing in again replaces any earlier session (for example a
        // browser tab that was closed without signing out), so "signed in" has a single meaning
        // and signing out always takes the node offline.
        sessions.deleteAllInBatch();
        byte[] tokenBytes = new byte[32];
        random.nextBytes(tokenBytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
        Instant expiresAt = Instant.now().plus(properties.sessionTtl());
        sessions.save(new Session(Crypto.sha256Hex(token), account.get().getId(), expiresAt));
        log.info("Local user logged in");
        events.publishEvent(new UserSignedInEvent());
        return new LoginResult(token, expiresAt);
    }

    public void logout(AuthenticatedUser user) {
        sessions.deleteById(user.tokenHash());
        log.info("Local user logged out");
    }

    public Optional<AuthenticatedUser> authenticate(String token) {
        if (token == null || token.isBlank() || token.length() > 128) {
            return Optional.empty();
        }
        String tokenHash = Crypto.sha256Hex(token);
        return sessions.findById(tokenHash)
                .filter(session -> session.expiresAt().isAfter(Instant.now()))
                .flatMap(session -> users.findById(session.userId()))
                .map(account -> new AuthenticatedUser(account.getId(), account.getUsername(), tokenHash));
    }

    /**
     * The node is online only while its owner is signed in. Without a session it exchanges
     * neither chat messages nor membership gossip: peers that already know it see it as
     * offline and queue messages for it, and peers that have never met it do not see it at all.
     */
    public boolean hasActiveSession() {
        return sessions.existsByExpiresAtAfter(Instant.now());
    }
}
