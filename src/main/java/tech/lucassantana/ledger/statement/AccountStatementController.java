package tech.lucassantana.ledger.statement;

import java.net.URI;
import java.security.Principal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tech.lucassantana.ledger.account.AccountNotFoundException;
import tech.lucassantana.ledger.account.AccountRepository;
import tech.lucassantana.ledger.money.Money;

@RestController
class AccountStatementController {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;

    private final AccountRepository accounts;
    private final JdbcClient jdbc;

    AccountStatementController(AccountRepository accounts, JdbcClient jdbc) {
        this.accounts = accounts;
        this.jdbc = jdbc;
    }

    @GetMapping("/accounts/{id}/statement")
    StatementPage getStatement(@PathVariable UUID id, Principal caller,
            @RequestParam(name = "limit", required = false) String limitParam,
            @RequestParam(name = "before", required = false) String beforeParam) {
        if (!accounts.existsByIdAndOwnerId(id, UUID.fromString(caller.getName()))) {
            throw new AccountNotFoundException(id);
        }

        int limit = pageLimit(limitParam);
        Long before = beforeSequence(beforeParam);
        String cursorPredicate = before == null ? "" : " and sequence < :before";
        var query = jdbc.sql("""
                        select transfer_id, sequence, amount_cents, occurred_at
                        from statement.statement_lines
                        where account_id = :accountId%s
                        order by sequence desc
                        limit :fetchLimit
                        """.formatted(cursorPredicate))
                .param("accountId", id)
                .param("fetchLimit", limit + 1);
        if (before != null) {
            query.param("before", before);
        }

        List<StatementLine> rows = query.query((rs, row) -> new StatementLine(
                rs.getObject("transfer_id", UUID.class), rs.getLong("sequence"),
                new Money(rs.getLong("amount_cents")).toString(),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant())).list();
        if (rows.size() <= limit) {
            return new StatementPage(rows, null);
        }
        List<StatementLine> page = rows.subList(0, limit);
        return new StatementPage(page, page.getLast().sequence());
    }

    private static int pageLimit(String value) {
        if (value == null) {
            return DEFAULT_LIMIT;
        }
        try {
            int limit = Integer.parseInt(value);
            if (limit >= 1 && limit <= MAX_LIMIT) {
                return limit;
            }
        } catch (NumberFormatException ignored) {
            // Invalid input gets the same problem as a limit outside the allowed range.
        }
        throw invalidPagination("limit must be an integer from 1 to " + MAX_LIMIT);
    }

    private static Long beforeSequence(String value) {
        if (value == null) {
            return null;
        }
        try {
            long before = Long.parseLong(value);
            if (before > 0) {
                return before;
            }
        } catch (NumberFormatException ignored) {
            // Invalid input gets the same problem as a non-positive cursor.
        }
        throw invalidPagination("before must be a positive 64-bit integer");
    }

    private static ErrorResponseException invalidPagination(String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, detail);
        problem.setType(URI.create("/problems/invalid-pagination"));
        problem.setTitle("invalid pagination");
        return new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, null);
    }

    record StatementLine(UUID transferId, long sequence, String amount, Instant occurredAt) {
    }

    record StatementPage(List<StatementLine> items, Long nextBefore) {
    }
}
