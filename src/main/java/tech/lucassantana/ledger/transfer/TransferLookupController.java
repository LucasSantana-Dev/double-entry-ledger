package tech.lucassantana.ledger.transfer;

import java.security.Principal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tech.lucassantana.ledger.account.Account;
import tech.lucassantana.ledger.money.Money;

@RestController
class TransferLookupController {

    private final JdbcClient jdbc;

    TransferLookupController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/transfers/{id}")
    TransferDetails getTransfer(@PathVariable UUID id, Principal caller) {
        return jdbc.sql("""
                        select nullif(t.from_account_id, :settlementId) as from_account_id,
                               t.to_account_id, t.amount_cents, t.created_at, t.reversal_of_id,
                               compensation.id as reversed_by_id
                        from transfers t
                        join accounts payer on payer.id = t.from_account_id
                        join accounts recipient on recipient.id = t.to_account_id
                        left join transfers compensation on compensation.reversal_of_id = t.id
                        where t.id = :id and t.to_account_id <> :settlementId
                          and (payer.owner_id = :ownerId or recipient.owner_id = :ownerId)
                        """)
                .param("id", id)
                .param("settlementId", Account.SETTLEMENT_ID)
                .param("ownerId", UUID.fromString(caller.getName()))
                .query((rs, row) -> {
                    UUID from = rs.getObject("from_account_id", UUID.class);
                    UUID reversalOf = rs.getObject("reversal_of_id", UUID.class);
                    MovementType type = reversalOf != null ? MovementType.REVERSAL
                            : from == null ? MovementType.DEPOSIT : MovementType.TRANSFER;
                    return new TransferDetails(id, type, from, rs.getObject("to_account_id", UUID.class),
                            new Money(rs.getLong("amount_cents")).toString(),
                            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                            reversalOf, rs.getObject("reversed_by_id", UUID.class));
                })
                .optional()
                .orElseThrow(() -> new TransferNotFoundException(id));
    }

    enum MovementType { TRANSFER, DEPOSIT, REVERSAL }

    record TransferDetails(UUID id, MovementType type, UUID fromAccountId, UUID toAccountId,
            String amount, Instant createdAt, UUID reversalOfId, UUID reversedById) {
    }
}
