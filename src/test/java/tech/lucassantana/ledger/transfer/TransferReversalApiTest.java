package tech.lucassantana.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.context.WebApplicationContext;
import tech.lucassantana.ledger.TestIdentity;
import tech.lucassantana.ledger.TestcontainersConfiguration;
import tech.lucassantana.ledger.money.Money;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class TransferReversalApiTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private TransferService service;

    private MockMvc mvc;
    private TestIdentity identity;

    @BeforeEach
    void setUp() throws Exception {
        mvc = TestIdentity.mvc(context);
        identity = TestIdentity.create(mvc);
    }

    @Test
    void reversesInFullAndReplaysWithoutDuplicates() throws Exception {
        UUID sender = openAccount();
        UUID recipient = openAccount();
        service.deposit(key(), sender, new Money(100_00));
        UUID original = transfer(sender, recipient, 30_00);
        String reversalKey = key();

        UUID reversal = id(reverse(original, reversalKey)
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"))
                .andExpect(jsonPath("$.fromAccountId").value(recipient.toString()))
                .andExpect(jsonPath("$.toAccountId").value(sender.toString()))
                .andExpect(jsonPath("$.amount").value("30.00"))
                .andExpect(jsonPath("$.reversalOfId").value(original.toString())));
        assertThat(reversal).isNotEqualTo(original);

        reverse(original, reversalKey)
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(reversal.toString()));
        reverse(original, key()).andExpect(status().is(422))
                .andExpect(jsonPath("$.type").value("/problems/transfer-already-reversed"));
        reverse(reversal, reversalKey).andExpect(status().is(422))
                .andExpect(jsonPath("$.type").value("/problems/idempotency-key-reused"));

        assertThat(balance(sender)).isEqualTo(100_00);
        assertThat(balance(recipient)).isZero();
        assertThat(compensations(original)).isEqualTo(1);
        assertEntries(original, sender, recipient, 30_00);
        assertEntries(reversal, recipient, sender, 30_00);
        assertThat(number("select count(*) from outbox_events where aggregate_id = ?", reversal)).isEqualTo(1);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(number("select count(*) from statement.statement_lines where transfer_id = ?", reversal))
                        .isEqualTo(2));
    }

    @Test
    void failedReversalLeavesTheKeyRetryable() throws Exception {
        UUID sender = openAccount();
        UUID recipient = openAccount();
        UUID third = openAccount();
        service.deposit(key(), sender, new Money(100_00));
        UUID original = transfer(sender, recipient, 30_00);
        transfer(recipient, third, 30_00);
        String reversalKey = key();

        reverse(original, reversalKey).andExpect(status().is(422))
                .andExpect(jsonPath("$.type").value("/problems/insufficient-funds"));

        assertThat(balance(sender)).isEqualTo(70_00);
        assertThat(balance(recipient)).isZero();
        assertThat(compensations(original)).isZero();
        assertThat(number("select count(*) from idempotency_keys where idempotency_key = ?",
                identity.scopedKey(reversalKey))).isZero();

        transfer(third, recipient, 30_00);
        reverse(original, reversalKey).andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"));
        assertThat(balance(sender)).isEqualTo(100_00);
        assertThat(balance(recipient)).isZero();
    }

    @Test
    void checksEligibilityAndRejectsBodies() throws Exception {
        UUID sender = openAccount();
        UUID recipient = openAccount();
        UUID deposit = service.deposit(key(), sender, new Money(100_00)).transfer().getId();
        UUID original = transfer(sender, recipient, 30_00);

        reverse(UUID.randomUUID(), key()).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("/problems/transfer-not-found"));
        reverse(deposit, key()).andExpect(status().is(422))
                .andExpect(jsonPath("$.type").value("/problems/invalid-transfer"));
        mvc.perform(post("/transfers/{id}/reversals", original)
                        .with(identity::authorize).header("Idempotency-Key", key())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"amount":"10.00"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("/problems/unexpected-reversal-body"));
        assertThat(compensations(original)).isZero();

        UUID reversal = id(reverse(original, key()).andExpect(status().isCreated()));
        reverse(reversal, key()).andExpect(status().is(422))
                .andExpect(jsonPath("$.type").value("/problems/invalid-transfer"));
        assertThat(compensations(reversal)).isZero();
    }

    @Test
    void competingKeysCommitOneCompensation() throws Exception {
        UUID sender = openAccount();
        UUID recipient = openAccount();
        service.deposit(key(), sender, new Money(100_00));
        service.deposit(key(), recipient, new Money(100_00)); // Covers both requests if uniqueness fails.
        UUID original = transfer(sender, recipient, 30_00);
        String firstKey = key();
        String secondKey = key();

        try (var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            var first = callers.submit(() -> concurrentReversal(original, firstKey, ready, start));
            var second = callers.submit(() -> concurrentReversal(original, secondKey, ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            MockHttpServletResponse firstResponse = first.get(20, TimeUnit.SECONDS);
            MockHttpServletResponse secondResponse = second.get(20, TimeUnit.SECONDS);
            assertThat(new int[] {firstResponse.getStatus(), secondResponse.getStatus()})
                    .containsExactlyInAnyOrder(201, 422);
            MockHttpServletResponse rejected = firstResponse.getStatus() == 422 ? firstResponse : secondResponse;
            assertThat(JsonPath.<String>read(rejected.getContentAsString(), "$.type"))
                    .isEqualTo("/problems/transfer-already-reversed");
        }

        assertThat(compensations(original)).isEqualTo(1);
        assertThat(balance(sender)).isEqualTo(100_00);
        assertThat(balance(recipient)).isEqualTo(100_00);
        assertThat(jdbc.sql("select count(*) from idempotency_keys where idempotency_key in (?, ?)")
                .params(identity.scopedKey(firstKey), identity.scopedKey(secondKey)).query(Long.class).single()).isEqualTo(1);
    }

    private MockHttpServletResponse concurrentReversal(UUID id, String key, CountDownLatch ready, CountDownLatch start)
            throws Exception {
        ready.countDown();
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        return reverse(id, key).andReturn().getResponse();
    }

    private ResultActions reverse(UUID id, String key) throws Exception {
        return mvc.perform(post("/transfers/{id}/reversals", id)
                .with(identity::authorize).header("Idempotency-Key", key));
    }

    private UUID openAccount() throws Exception {
        return id(mvc.perform(post("/accounts").with(identity::authorize)).andExpect(status().isCreated()));
    }

    private static UUID id(ResultActions result) throws Exception {
        return UUID.fromString(JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id"));
    }

    private UUID transfer(UUID from, UUID to, long cents) {
        return service.transfer(key(), from, to, new Money(cents)).transfer().getId();
    }

    private long balance(UUID account) {
        return number("select balance_cents from accounts where id = ?", account);
    }

    private long compensations(UUID original) {
        return number("select count(*) from transfers where reversal_of_id = ?", original);
    }

    private void assertEntries(UUID transfer, UUID debit, UUID credit, long cents) {
        assertThat(jdbc.sql("select account_id, amount_cents from entries where transfer_id = ?")
                .param(transfer).query((rs, index) -> new EntryEffect(
                        rs.getObject("account_id", UUID.class), rs.getLong("amount_cents"))).list())
                .containsExactlyInAnyOrder(new EntryEffect(debit, -cents), new EntryEffect(credit, cents));
    }

    private long number(String sql, Object parameter) {
        return jdbc.sql(sql).param(parameter).query(Long.class).single();
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private record EntryEffect(UUID account, long cents) {
    }
}
