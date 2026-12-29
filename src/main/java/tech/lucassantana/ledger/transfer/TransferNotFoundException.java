package tech.lucassantana.ledger.transfer;

import java.util.UUID;

public class TransferNotFoundException extends RuntimeException {

    public TransferNotFoundException(UUID id) {
        super("no transfer found with id " + id);
    }
}
