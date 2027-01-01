package tech.lucassantana.ledger.idempotency;

public class IdempotencyKeyReusedException extends RuntimeException {

    public IdempotencyKeyReusedException() {
        super("this idempotency key was already used with a different request");
    }
}
