package tech.lucassantana.ledger.security;

import java.util.List;
import java.util.UUID;
import org.springframework.security.core.userdetails.User;

final class LedgerUser extends User {

    private final UUID id;

    LedgerUser(UUID id, String username, String passwordHash) {
        super(username, passwordHash, List.of());
        this.id = id;
    }

    UUID id() {
        return id;
    }
}
