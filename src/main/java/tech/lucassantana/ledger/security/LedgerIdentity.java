package tech.lucassantana.ledger.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Repository;

@Repository
class LedgerIdentity implements UserDetailsService {

    private final JdbcClient jdbc;
    private final SecureRandom random = new SecureRandom();

    LedgerIdentity(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    boolean register(UUID userId, String username, String passwordHash) {
        return jdbc.sql("""
                insert into ledger_users (id, username, password_hash) values (?, ?, ?)
                on conflict (username) do nothing
                """)
                .params(userId, username, passwordHash)
                .update() == 1;
    }

    @Override
    public UserDetails loadUserByUsername(String username) {
        return jdbc.sql("select id, username, password_hash from ledger_users where username = ?")
                .param(username)
                .query((rs, row) -> new LedgerUser(rs.getObject("id", UUID.class), rs.getString("username"),
                        rs.getString("password_hash")))
                .optional()
                .orElseThrow(() -> new UsernameNotFoundException("Unknown user"));
    }

    SessionReceipt issue(UUID userId) {
        byte[] entropy = new byte[32];
        random.nextBytes(entropy);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(entropy);
        Instant expiresAt = jdbc.sql("""
                insert into ledger_sessions (token_digest, user_id, expires_at)
                values (?, ?, statement_timestamp() + interval '1 hour')
                returning expires_at
                """)
                .params(digest(token), userId)
                .query((rs, row) -> rs.getObject("expires_at", OffsetDateTime.class).toInstant())
                .single();
        return new SessionReceipt(userId, token, expiresAt);
    }

    Optional<LedgerSession> authenticate(String token) {
        String digest = digest(token);
        return jdbc.sql("""
                select user_id from ledger_sessions
                where token_digest = ? and expires_at > statement_timestamp()
                """)
                .param(digest)
                .query((rs, row) -> new LedgerSession(rs.getObject("user_id", UUID.class), digest))
                .optional();
    }

    void revoke(LedgerSession session) {
        jdbc.sql("delete from ledger_sessions where token_digest = ? and user_id = ?")
                .params(session.digest(), session.userId())
                .update();
    }

    private static String digest(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    record SessionReceipt(UUID userId, String token, Instant expiresAt) {

        @Override
        public String toString() {
            return "SessionReceipt[userId=" + userId + ", expiresAt=" + expiresAt + "]";
        }
    }
}
