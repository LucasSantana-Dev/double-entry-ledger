package tech.lucassantana.ledger.transfer;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.net.URI;
import java.security.Principal;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tech.lucassantana.ledger.account.Account;
import tech.lucassantana.ledger.account.AccountNotFoundException;
import tech.lucassantana.ledger.account.AccountRepository;
import tech.lucassantana.ledger.idempotency.InvalidIdempotencyKeyException;
import tech.lucassantana.ledger.money.Money;

@RestController
class TransferController {

    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    /** Same header name Stripe uses to flag a replayed response. */
    private static final String REPLAYED = "Idempotent-Replayed";

    private final TransferService service;
    private final AccountRepository accounts;
    private final TransferRepository transfers;

    TransferController(TransferService service, AccountRepository accounts, TransferRepository transfers) {
        this.service = service;
        this.accounts = accounts;
        this.transfers = transfers;
    }

    @PostMapping("/transfers")
    ResponseEntity<TransferResponse> transfer(
            @RequestHeader(IDEMPOTENCY_KEY) String key, @Valid @RequestBody TransferRequest request,
            Principal caller) {
        UUID ownerId = UUID.fromString(caller.getName());
        requireOwner(request.fromAccountId(), ownerId);
        requireCustomerDestination(request.toAccountId());
        TransferOutcome outcome = service.transfer(scopedKey(ownerId, key), request.fromAccountId(),
                request.toAccountId(), Money.parse(request.amount()));
        Transfer t = outcome.transfer();
        return created(outcome, new TransferResponse(
                t.getId(), t.getFromAccountId(), t.getToAccountId(), amount(t), t.getCreatedAt()));
    }

    @PostMapping("/deposits")
    ResponseEntity<DepositResponse> deposit(
            @RequestHeader(IDEMPOTENCY_KEY) String key, @Valid @RequestBody DepositRequest request,
            Principal caller) {
        UUID ownerId = UUID.fromString(caller.getName());
        requireOwner(request.accountId(), ownerId);
        TransferOutcome outcome = service.deposit(scopedKey(ownerId, key), request.accountId(),
                Money.parse(request.amount()));
        Transfer t = outcome.transfer();
        return created(outcome, new DepositResponse(t.getId(), t.getToAccountId(), amount(t), t.getCreatedAt()));
    }

    @PostMapping("/transfers/{id}/reversals")
    ResponseEntity<ReversalResponse> reverse(
            @PathVariable UUID id, @RequestHeader(IDEMPOTENCY_KEY) String key, Principal caller,
            HttpServletRequest request)
            throws IOException {
        if (request.getInputStream().read() != -1) {
            var problem = new ResponseStatusException(HttpStatus.BAD_REQUEST, "A reversal request must have an empty body.");
            problem.getBody().setType(URI.create("/problems/unexpected-reversal-body"));
            throw problem;
        }
        UUID ownerId = UUID.fromString(caller.getName());
        Transfer original = transfers.findById(id).orElseThrow(() -> new TransferNotFoundException(id));
        boolean ownsRecipient = accounts.existsByIdAndOwnerId(original.getToAccountId(), ownerId);
        boolean reversalParticipant = original.getReversalOfId() != null
                && accounts.existsByIdAndOwnerId(original.getFromAccountId(), ownerId);
        if (!ownsRecipient && !reversalParticipant) {
            throw new TransferNotFoundException(id);
        }
        if (!Account.SETTLEMENT_ID.equals(original.getFromAccountId())
                && !accounts.existsByIdAndOwnerIdIsNotNull(original.getFromAccountId())) {
            throw new TransferNotFoundException(id);
        }
        TransferOutcome outcome = service.reverse(scopedKey(ownerId, key), id);
        Transfer t = outcome.transfer();
        return created(outcome, new ReversalResponse(
                t.getId(), t.getFromAccountId(), t.getToAccountId(), amount(t), t.getCreatedAt(), t.getReversalOfId()));
    }

    private static <T> ResponseEntity<T> created(TransferOutcome outcome, T body) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.CREATED);
        if (outcome.replayed()) {
            response.header(REPLAYED, "true");
        }
        return response.body(body);
    }

    private void requireOwner(UUID accountId, UUID ownerId) {
        if (!accounts.existsByIdAndOwnerId(accountId, ownerId)) {
            throw new AccountNotFoundException(accountId);
        }
    }

    private void requireCustomerDestination(UUID accountId) {
        if (!accounts.existsByIdAndOwnerIdIsNotNull(accountId)) {
            throw new AccountNotFoundException(accountId);
        }
    }

    private static String scopedKey(UUID ownerId, String key) {
        if (key.isBlank() || key.length() > 255) {
            throw new InvalidIdempotencyKeyException();
        }
        return ownerId + ":" + key;
    }

    private static String amount(Transfer transfer) {
        return new Money(transfer.getAmountCents()).toString();
    }

    record TransferRequest(@NotNull UUID fromAccountId, @NotNull UUID toAccountId, @NotNull String amount) {
    }

    record DepositRequest(@NotNull UUID accountId, @NotNull String amount) {
    }

    record TransferResponse(UUID id, UUID fromAccountId, UUID toAccountId, String amount, Instant createdAt) {
    }

    record ReversalResponse(UUID id, UUID fromAccountId, UUID toAccountId, String amount, Instant createdAt,
            UUID reversalOfId) {
    }

    record DepositResponse(UUID id, UUID accountId, String amount, Instant createdAt) {
    }
}
