package tech.lucassantana.ledger.transfer;

import java.util.UUID;

public class TransferAlreadyReversedException extends RuntimeException {

    TransferAlreadyReversedException(UUID originalId) {
        super("transfer " + originalId + " has already been reversed");
    }
}
