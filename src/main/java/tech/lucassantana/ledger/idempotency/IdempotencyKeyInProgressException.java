package tech.lucassantana.ledger.idempotency;

public class IdempotencyKeyInProgressException extends RuntimeException {

    public IdempotencyKeyInProgressException() {
        super("a request with this idempotency key is still being processed. Retry later.");
    }
}
