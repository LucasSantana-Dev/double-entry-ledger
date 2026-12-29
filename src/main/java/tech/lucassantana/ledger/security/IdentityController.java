package tech.lucassantana.ledger.security;

import java.net.URI;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
class IdentityController {

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_-]{3,64}");

    private final LedgerIdentity identities;
    private final PasswordEncoder encoder;
    private final AuthenticationManager passwords;

    IdentityController(LedgerIdentity identities, PasswordEncoder encoder, AuthenticationManager passwords) {
        this.identities = identities;
        this.encoder = encoder;
        this.passwords = passwords;
    }

    @PostMapping("/users")
    ResponseEntity<?> register(@RequestBody IdentityInput body) {
        Credentials input = credentials(body);
        if (input == null) {
            return ResponseEntity.badRequest().body(invalidInput());
        }

        UUID userId = UUID.randomUUID();
        if (!identities.register(userId, input.username, encoder.encode(input.password))) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(problem(HttpStatus.CONFLICT,
                    "username-in-use", "Username already in use", "Choose a different username."));
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(new UserReceipt(userId, input.username));
    }

    @PostMapping("/sessions")
    ResponseEntity<?> login(@RequestBody IdentityInput body) {
        Credentials input = credentials(body);
        if (input == null) {
            return ResponseEntity.badRequest().body(invalidInput());
        }

        Authentication authenticated;
        try {
            authenticated = passwords.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(input.username, input.password));
        } catch (BadCredentialsException failure) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                    .body(problem(HttpStatus.UNAUTHORIZED, "invalid-credentials", "Invalid credentials",
                            "The username or password is incorrect."));
        }
        LedgerUser user = (LedgerUser) authenticated.getPrincipal();
        return ResponseEntity.ok(identities.issue(user.id()));
    }

    @DeleteMapping("/sessions/current")
    ResponseEntity<Void> revoke(Authentication caller) {
        identities.revoke((LedgerSession) caller.getPrincipal());
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail malformedCredentials() {
        return invalidInput();
    }

    private static Credentials credentials(IdentityInput body) {
        JsonNode username = body.username();
        JsonNode password = body.password();
        if (username == null || password == null || !username.isString() || !password.isString()) {
            return null;
        }
        String name = username.asString();
        String secret = password.asString();
        if (!USERNAME.matcher(name).matches() || secret.length() < 12 || secret.length() > 128) {
            return null;
        }
        return new Credentials(name, secret);
    }

    private static ProblemDetail invalidInput() {
        return problem(HttpStatus.BAD_REQUEST, "invalid-identity-input", "Invalid identity input",
                "Provide a username with 3 to 64 letters, digits, underscores or hyphens and a password with 12 to 128 characters.");
    }

    private static ProblemDetail problem(HttpStatus status, String type, String title, String detail) {
        ProblemDetail value = ProblemDetail.forStatusAndDetail(status, detail);
        value.setType(URI.create("/problems/" + type));
        value.setTitle(title);
        return value;
    }

    private record Credentials(String username, String password) {

        @Override
        public String toString() {
            return "Credentials[username=" + username + "]";
        }
    }

    record IdentityInput(JsonNode username, JsonNode password) {

        @Override
        public String toString() {
            return "IdentityInput[redacted]";
        }
    }

    record UserReceipt(UUID userId, String username) {
    }
}
