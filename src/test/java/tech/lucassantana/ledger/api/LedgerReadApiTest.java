package tech.lucassantana.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.context.WebApplicationContext;
import tech.lucassantana.ledger.TestIdentity;
import tech.lucassantana.ledger.TestcontainersConfiguration;
import tech.lucassantana.ledger.account.Account;
import tech.lucassantana.ledger.account.AccountRepository;
import tech.lucassantana.ledger.money.Money;
import tech.lucassantana.ledger.transfer.TransferService;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class LedgerReadApiTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    AccountRepository accounts;

    @Autowired
    TransferService transfers;

    @Autowired
    JdbcClient jdbc;

    MockMvc mvc;
    private TestIdentity identity;

    @BeforeEach
    void setUp() throws Exception {
        mvc = TestIdentity.mvc(context);
        identity = TestIdentity.create(mvc);
    }

    @Test
    void looksUpDepositsTransfersAndBothDirectionsOfTheReversalLink() throws Exception {
        UUID alice = openAccount();
        UUID bob = openAccount();
        UUID deposit = deposit(alice);
        UUID original = transfer(alice, bob, 3_00);

        String depositDetails = mvc.perform(get("/transfers/{id}", deposit).with(identity::authorize))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(deposit.toString()))
                .andExpect(jsonPath("$.type").value("DEPOSIT"))
                .andExpect(jsonPath("$.fromAccountId").value(nullValue()))
                .andExpect(jsonPath("$.toAccountId").value(alice.toString()))
                .andExpect(jsonPath("$.amount").value("20.00"))
                .andExpect(jsonPath("$.createdAt").isString())
                .andExpect(jsonPath("$.reversalOfId").value(nullValue()))
                .andExpect(jsonPath("$.reversedById").value(nullValue()))
                .andReturn().getResponse().getContentAsString();
        assertThat(depositDetails).doesNotContain(Account.SETTLEMENT_ID.toString(), "idempotency");

        mvc.perform(get("/transfers/{id}", original).with(identity::authorize))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("TRANSFER"))
                .andExpect(jsonPath("$.fromAccountId").value(alice.toString()))
                .andExpect(jsonPath("$.toAccountId").value(bob.toString()))
                .andExpect(jsonPath("$.reversedById").value(nullValue()));

        UUID compensation = reverse(original);

        mvc.perform(get("/transfers/{id}", original).with(identity::authorize))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value("3.00"))
                .andExpect(jsonPath("$.reversalOfId").value(nullValue()))
                .andExpect(jsonPath("$.reversedById").value(compensation.toString()));
        mvc.perform(get("/transfers/{id}", compensation).with(identity::authorize))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("REVERSAL"))
                .andExpect(jsonPath("$.fromAccountId").value(bob.toString()))
                .andExpect(jsonPath("$.toAccountId").value(alice.toString()))
                .andExpect(jsonPath("$.amount").value("3.00"))
                .andExpect(jsonPath("$.reversalOfId").value(original.toString()))
                .andExpect(jsonPath("$.reversedById").value(nullValue()));

        mvc.perform(get("/transfers/{id}", UUID.randomUUID()).with(identity::authorize))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("/problems/transfer-not-found"));
        mvc.perform(get("/transfers/{id}", "invalid").with(identity::authorize))
                .andExpect(status().isBadRequest());
    }

    @Test
    void followsAnExclusiveCursorWhileNewReversalLinesReachTheProjection() throws Exception {
        UUID alice = openAccount();
        UUID bob = openAccount();
        UUID deposit = deposit(alice);
        UUID older = transfer(alice, bob, 3_00);
        UUID newer = transfer(alice, bob, 5_00);
        awaitLines(alice, 3);

        String first = mvc.perform(get("/accounts/{id}/statement", alice)
                        .with(identity::authorize).param("limit", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].transferId").value(newer.toString()))
                .andExpect(jsonPath("$.items[0].amount").value("-5.00"))
                .andExpect(jsonPath("$.items[0].occurredAt").isString())
                .andExpect(jsonPath("$.items[1].transferId").value(older.toString()))
                .andReturn().getResponse().getContentAsString();
        Number cursor = JsonPath.read(first, "$.nextBefore");
        Number lastSequence = JsonPath.read(first, "$.items[1].sequence");
        assertThat(cursor.longValue()).isEqualTo(lastSequence.longValue());

        UUID compensation = reverse(older);
        awaitLines(alice, 4);
        awaitLines(bob, 3);

        mvc.perform(get("/accounts/{id}/statement", alice).with(identity::authorize).param("limit", "2")
                        .param("before", cursor.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].transferId").value(deposit.toString()))
                .andExpect(jsonPath("$.items[0].amount").value("20.00"))
                .andExpect(jsonPath("$.nextBefore").value(nullValue()));
        mvc.perform(get("/accounts/{id}/statement", alice).with(identity::authorize).param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].transferId").value(compensation.toString()))
                .andExpect(jsonPath("$.items[0].amount").value("3.00"));
        mvc.perform(get("/accounts/{id}/statement", bob).with(identity::authorize))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].transferId").value(compensation.toString()))
                .andExpect(jsonPath("$.items[0].amount").value("-3.00"))
                .andExpect(jsonPath("$.items[1].transferId").value(newer.toString()))
                .andExpect(jsonPath("$.items[1].amount").value("5.00"))
                .andExpect(jsonPath("$.items[2].transferId").value(older.toString()))
                .andExpect(jsonPath("$.nextBefore").value(nullValue()));
    }

    @Test
    void returnsEmptyPagesAndHidesUnknownAndSettlementAccounts() throws Exception {
        UUID empty = openAccount();
        mvc.perform(get("/accounts/{id}/statement", empty).with(identity::authorize))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.nextBefore").value(nullValue()));

        UUID funded = openAccount();
        deposit(funded);
        awaitLines(funded, 1);
        mvc.perform(get("/accounts/{id}/statement", funded).with(identity::authorize).param("before", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.nextBefore").value(nullValue()));
        mvc.perform(get("/accounts/{id}/statement", funded).with(identity::authorize).param("before", Long.toString(Long.MAX_VALUE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1));

        for (UUID hidden : new UUID[] {UUID.randomUUID(), Account.SETTLEMENT_ID}) {
            mvc.perform(get("/accounts/{id}/statement", hidden).with(identity::authorize))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.type").value("/problems/account-not-found"));
        }
    }

    @Test
    void rejectsInvalidLimitsAndCursors() throws Exception {
        UUID account = openAccount();
        for (String limit : new String[] {"", "0", "-1", "101", "1.5", Integer.MAX_VALUE + "0"}) {
            assertInvalidPagination(mvc.perform(get("/accounts/{id}/statement", account)
                    .with(identity::authorize).param("limit", limit)));
        }
        for (String before : new String[] {"", "0", "-1", "abc", Long.MAX_VALUE + "0"}) {
            assertInvalidPagination(mvc.perform(get("/accounts/{id}/statement", account)
                    .with(identity::authorize).param("before", before)));
        }
        mvc.perform(get("/accounts/{id}/statement", account).with(identity::authorize).param("limit", "100"))
                .andExpect(status().isOk());
    }

    private static void assertInvalidPagination(ResultActions action) throws Exception {
        action.andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("/problems/invalid-pagination"));
    }

    private UUID openAccount() {
        return accounts.save(Account.openCustomer(identity.id())).getId();
    }

    private UUID deposit(UUID account) {
        return transfers.deposit(key(), account, new Money(20_00)).transfer().getId();
    }

    private UUID transfer(UUID from, UUID to, long cents) {
        return transfers.transfer(key(), from, to, new Money(cents)).transfer().getId();
    }

    private UUID reverse(UUID id) throws Exception {
        String body = mvc.perform(post("/transfers/{id}/reversals", id)
                        .with(identity::authorize).header("Idempotency-Key", key()))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    private void awaitLines(UUID account, long count) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(jdbc.sql("""
                        select count(*) from statement.statement_lines where account_id = ?
                        """).param(account).query(Long.class).single()).isEqualTo(count));
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }
}
