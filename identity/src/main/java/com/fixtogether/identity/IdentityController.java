package com.fixtogether.identity;

import com.fixtogether.common.SecurityConfig;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import javax.crypto.SecretKey;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
class IdentityController {
    private final JdbcClient db;
    private final NimbusJwtEncoder encoder;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();

    IdentityController(JdbcClient db, SecretKey key) {
        this.db = db;
        this.encoder = NimbusJwtEncoder.withSecretKey(key).build();
    }

    @Bean
    ApplicationRunner seedDemoAccounts() {
        return args -> {
            if (db.sql("SELECT COUNT(*) FROM accounts").query(Integer.class).single() > 0) {
                return;
            }
            String hash = passwords.encode("FixTogether123!");
            for (Profile profile : List.of(
                    new Profile("asha@fix.test", "Asha Rao", "RESIDENT", "Maple Heights"),
                    new Profile("dev@fix.test", "Dev Shah", "RESIDENT", "Maple Heights"),
                    new Profile("ira@fix.test", "Ira Sen", "RESIDENT", "Maple Heights"),
                    new Profile("coordinator@fix.test", "Mira Das", "COORDINATOR", null),
                    new Profile("tech@fix.test", "Ravi Kumar", "TECHNICIAN", null),
                    new Profile("tech2@fix.test", "Noor Ali", "TECHNICIAN", null))) {
                db.sql("""
                        INSERT INTO accounts (email, display_name, password_hash, role, building)
                        VALUES (:email, :name, :hash, :role, :building)
                        ON DUPLICATE KEY UPDATE email = email
                        """)
                        .param("email", profile.email()).param("name", profile.name())
                        .param("hash", hash).param("role", profile.role())
                        .param("building", profile.building()).update();
            }
        };
    }

    @PostMapping("/login")
    LoginResult login(@RequestBody Credentials credentials) {
        if (credentials.email() == null || credentials.password() == null
                || credentials.email().length() > 120 || credentials.password().length() > 72) {
            throw invalidLogin();
        }
        var account = db.sql("""
                SELECT email, display_name, password_hash, role, building
                FROM accounts WHERE email = :email
                """)
                .param("email", credentials.email().strip().toLowerCase(Locale.ROOT))
                .query((rs, row) -> new Account(new Profile(rs.getString("email"),
                        rs.getString("display_name"), rs.getString("role"), rs.getString("building")),
                        rs.getString("password_hash")))
                .optional().orElseThrow(IdentityController::invalidLogin);
        if (!passwords.matches(credentials.password(), account.passwordHash())) {
            throw invalidLogin();
        }

        Profile profile = account.profile();
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer(SecurityConfig.ISSUER).subject(profile.email())
                .issuedAt(now).expiresAt(now.plusSeconds(3600))
                .claim("name", profile.name()).claim("roles", List.of(profile.role()));
        if (profile.building() != null) {
            claims.claim("building", profile.building());
        }
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
        return new LoginResult(token, profile);
    }

    @GetMapping("/technicians")
    @PreAuthorize("hasRole('COORDINATOR')")
    List<Technician> technicians() {
        return db.sql("SELECT email, display_name FROM accounts WHERE role = 'TECHNICIAN' ORDER BY display_name")
                .query((rs, row) -> new Technician(rs.getString("email"), rs.getString("display_name"))).list();
    }

    private static ResponseStatusException invalidLogin() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Check your email and password.");
    }

    record Credentials(String email, String password) {}
    record Profile(String email, String name, String role, String building) {}
    record Account(Profile profile, String passwordHash) {}
    record LoginResult(String token, Profile profile) {}
    record Technician(String email, String name) {}
}
