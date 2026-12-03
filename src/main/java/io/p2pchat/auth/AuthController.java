package io.p2pchat.auth;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    public record Credentials(@NotBlank @Size(max = 64) String username,
                              @NotBlank @Size(max = 128) String password) {
    }

    /** Lets the UI choose between first-run setup and login. Reveals nothing else. */
    @GetMapping("/status")
    Map<String, Boolean> status() {
        return Map.of("registered", authService.isRegistered());
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, String> register(@Valid @RequestBody Credentials credentials) {
        authService.register(credentials.username(), credentials.password());
        return Map.of("username", credentials.username());
    }

    @PostMapping("/login")
    AuthService.LoginResult login(@Valid @RequestBody Credentials credentials) {
        return authService.login(credentials.username(), credentials.password());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@AuthenticationPrincipal AuthenticatedUser user) {
        authService.logout(user);
    }

    @GetMapping("/me")
    Map<String, String> me(@AuthenticationPrincipal AuthenticatedUser user) {
        return Map.of("username", user.username());
    }
}
