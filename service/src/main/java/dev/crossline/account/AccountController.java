package dev.crossline.account;

import dev.crossline.CrosslineProperties;
import dev.crossline.web.CurrentUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class AccountController {
    private final AppUserRepository users;
    private final PasswordEncoder passwords;
    private final JwtEncoder tokens;
    private final CrosslineProperties properties;
    /** Compared against when the email is unknown, so both cases take as long. */
    private final String decoyHash;

    AccountController(AppUserRepository users, PasswordEncoder passwords, JwtEncoder tokens, CrosslineProperties properties) {
        this.users = users;
        this.passwords = passwords;
        this.tokens = tokens;
        this.properties = properties;
        this.decoyHash = passwords.encode("no such user");
    }

    // BCrypt reads only the first 72 bytes of a password.
    record Registration(@NotBlank @Email @Size(max = 254) String email, @NotBlank @Size(min = 10, max = 72) String password) {}

    record Login(@NotBlank String email, @NotBlank String password) {}

    record Session(String token, Instant expiresAt) {}

    record Profile(String email, String phone) {}

    record Phone(@Pattern(regexp = "\\+[1-9]\\d{7,14}", message = "use the international format, such as +14155550100") String phone) {}

    @PostMapping("/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    Session register(@Valid @RequestBody Registration request) {
        try {
            AppUser user = users.saveAndFlush(new AppUser(request.email().trim(), passwords.encode(request.password())));
            return session(user);
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That email is already registered.");
        }
    }

    @PostMapping("/auth/login")
    Session login(@Valid @RequestBody Login request) {
        Optional<AppUser> user = users.findByEmailIgnoreCase(request.email().trim());
        boolean matches = passwords.matches(request.password(), user.map(AppUser::getPasswordHash).orElse(decoyHash));
        if (user.isEmpty() || !matches) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Email or password is wrong.");
        }
        return session(user.get());
    }

    @GetMapping("/me")
    Profile me(@AuthenticationPrincipal Jwt jwt) {
        AppUser user = find(jwt);
        return new Profile(user.getEmail(), user.getPhone());
    }

    /** Text messages go to this number. Null clears it. */
    @PutMapping("/me/phone")
    Profile setPhone(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Phone request) {
        AppUser user = find(jwt);
        user.setPhone(request.phone());
        users.save(user);
        return new Profile(user.getEmail(), user.getPhone());
    }

    private AppUser find(Jwt jwt) {
        return users.findById(CurrentUser.id(jwt))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "This account no longer exists."));
    }

    private Session session(AppUser user) {
        Instant now = Instant.now();
        Instant expires = now.plus(properties.tokenLifetime());
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("crossline").subject(user.getId().toString()).issuedAt(now).expiresAt(expires).build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return new Session(tokens.encode(JwtEncoderParameters.from(header, claims)).getTokenValue(), expires);
    }
}
