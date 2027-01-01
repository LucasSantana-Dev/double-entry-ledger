package tech.lucassantana.ledger.security;

import java.security.Principal;
import java.util.UUID;

record LedgerSession(UUID userId, String digest) implements Principal {

    @Override
    public String getName() {
        return userId.toString();
    }

    @Override
    public String toString() {
        return getName();
    }
}
