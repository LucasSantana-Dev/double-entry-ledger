package tech.lucassantana.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;
import tech.lucassantana.ledger.TestIdentity;
import tech.lucassantana.ledger.TestcontainersConfiguration;
import tech.lucassantana.ledger.account.Account;
import tech.lucassantana.ledger.account.AccountRepository;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class AccountIsolationApiTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private AccountRepository accounts;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = TestIdentity.mvc(context);
    }

    @Test
    void ledgerOperationsRequireAuthentication() throws Exception {
        UUID resource = UUID.randomUUID();
        for (MockHttpServletRequestBuilder operation : List.of(
                post("/accounts"),
                get("/accounts/{id}", resource),
                get("/accounts/{id}/statement", resource),
                post("/deposits"),
                post("/transfers"),
                get("/transfers/{id}", resource),
                post("/transfers/{id}/reversals", resource))) {
            mvc.perform(operation).andExpect(status().isUnauthorized());
        }
        byte[] unknownCredential = new byte[32];
        new SecureRandom().nextBytes(unknownCredential);
        mvc.perform(get("/accounts/{id}", resource).header(HttpHeaders.AUTHORIZATION,
                        authorization(Base64.getUrlEncoder().withoutPadding().encodeToString(unknownCredential))))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/openapi.yaml")).andExpect(status().isOk());
    }

    @Test
    void verifiesPasswordsAndInvalidatesSessions() throws Exception {
        String username = "test_" + UUID.randomUUID();
        String password = UUID.randomUUID().toString();
        String credentials = credentials(username, password);
        String user = value(register(credentials).andExpect(status().isCreated()), "$.userId");

        register(credentials).andExpect(status().isConflict());
        register(credentials("short_password", "too-short")).andExpect(status().isBadRequest());
        login(credentials(username, UUID.randomUUID().toString())).andExpect(status().isUnauthorized());
        login(credentials("missing_" + UUID.randomUUID(), password)).andExpect(status().isUnauthorized());

        var login = login(credentials).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(jsonPath("$.userId").value(user))
                .andReturn().getResponse();
        String session = JsonPath.read(login.getContentAsString(), "$.token");
        Instant expiresAt = Instant.parse(JsonPath.read(login.getContentAsString(), "$.expiresAt"));
        assertThat(expiresAt).isAfter(Instant.now());

        String storedHash = passwordHash(user);
        String storedDigest = jdbc.sql("select token_digest from ledger_sessions where user_id = ?")
                .param(UUID.fromString(user)).query(String.class).single();
        assertThat(!storedHash.equals(password) && !storedDigest.equals(session))
                .as("credential material is never stored in cleartext").isTrue();

        String secondUser = value(register(credentials("test_" + UUID.randomUUID(), password))
                .andExpect(status().isCreated()), "$.userId");
        assertThat(!storedHash.equals(passwordHash(secondUser))).as("equal passwords receive different salts").isTrue();

        String authorization = authorization(session);
        String fresh = value(login(credentials).andExpect(status().isOk()), "$.token");
        mvc.perform(post("/accounts").header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isCreated());
        mvc.perform(delete("/sessions/current").header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isNoContent());
        mvc.perform(post("/accounts").header(HttpHeaders.AUTHORIZATION, authorization))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/accounts").header(HttpHeaders.AUTHORIZATION, authorization(fresh)))
                .andExpect(status().isCreated());
        jdbc.sql("update ledger_sessions set expires_at = now() - interval '5 minutes' where user_id = ?")
                .param(UUID.fromString(user)).update();
        mvc.perform(post("/accounts").header(HttpHeaders.AUTHORIZATION, authorization(fresh)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void accountOwnersAndTransferParticipants() throws Exception {
        TestIdentity alice = TestIdentity.create(mvc);
        TestIdentity bob = TestIdentity.create(mvc);
        TestIdentity outsider = TestIdentity.create(mvc);
        UUID source = UUID.fromString(value(mvc.perform(post("/accounts").with(alice::authorize)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"ownerId":"%s"}
                                """.formatted(bob.id())))
                .andExpect(status().isCreated()), "$.id"));
        assertThat(jdbc.sql("select owner_id from accounts where id = ?")
                .param(source).query(UUID.class).single()).isEqualTo(alice.id());
        UUID destination = openAccount(bob);
        UUID ownerless = accounts.save(Account.openCustomer()).getId();

        String deposit = value(deposit(alice, source, "100.00", key())
                .andExpect(status().isCreated()), "$.id");
        deposit(bob, source, "10.00", key()).andExpect(status().isNotFound());
        mvc.perform(get("/accounts/{id}", source).with(bob::authorize)).andExpect(status().isNotFound());
        mvc.perform(get("/accounts/{id}/statement", source).with(bob::authorize)).andExpect(status().isNotFound());
        mvc.perform(get("/accounts/{id}/statement", source).with(alice::authorize)).andExpect(status().isOk());
        mvc.perform(get("/transfers/{id}", deposit).with(bob::authorize)).andExpect(status().isNotFound());

        for (UUID inaccessible : List.of(ownerless, Account.SETTLEMENT_ID)) {
            mvc.perform(get("/accounts/{id}", inaccessible).with(alice::authorize)).andExpect(status().isNotFound());
            transfer(alice, source, inaccessible, "50.00", key()).andExpect(status().isNotFound());
        }
        transfer(bob, source, destination, "50.00", key()).andExpect(status().isNotFound());

        String movement = value(transfer(alice, source, destination, "30.00", key())
                .andExpect(status().isCreated()), "$.id");
        mvc.perform(get("/transfers/{id}", movement).with(alice::authorize)).andExpect(status().isOk());
        mvc.perform(get("/transfers/{id}", movement).with(bob::authorize)).andExpect(status().isOk());
        mvc.perform(get("/transfers/{id}", movement).with(outsider::authorize)).andExpect(status().isNotFound());
        assertBalance(alice, source, "70.00");
        assertBalance(bob, destination, "30.00");
    }

    @Test
    void reversalPermissionsAndReplayIsolation() throws Exception {
        TestIdentity alice = TestIdentity.create(mvc);
        TestIdentity bob = TestIdentity.create(mvc);
        TestIdentity outsider = TestIdentity.create(mvc);
        UUID source = openAccount(alice);
        UUID destination = openAccount(bob);

        String sharedKey = key();
        String firstDeposit = value(deposit(alice, source, "100.00", sharedKey)
                .andExpect(status().isCreated()), "$.id");
        deposit(bob, source, "100.00", sharedKey).andExpect(status().isNotFound());
        String secondDeposit = value(deposit(bob, destination, "20.00", sharedKey)
                .andExpect(status().isCreated()).andExpect(header().doesNotExist("Idempotent-Replayed")), "$.id");
        assertThat(firstDeposit).isNotEqualTo(secondDeposit);
        deposit(alice, source, "100.00", sharedKey).andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(firstDeposit));

        String transferKey = key();
        UUID original = UUID.fromString(value(transfer(alice, source, destination, "30.00", transferKey)
                .andExpect(status().isCreated()), "$.id"));
        transfer(bob, source, destination, "30.00", transferKey).andExpect(status().isNotFound());

        String reversalKey = key();
        reverse(alice, original, reversalKey).andExpect(status().isNotFound());
        reverse(outsider, original, reversalKey).andExpect(status().isNotFound());
        String reversal = value(reverse(bob, original, reversalKey).andExpect(status().isCreated()), "$.id");
        reverse(bob, original, reversalKey).andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(reversal));
        reverse(alice, original, reversalKey).andExpect(status().isNotFound());
        reverse(outsider, original, reversalKey).andExpect(status().isNotFound());
        mvc.perform(get("/transfers/{id}", reversal).with(alice::authorize)).andExpect(status().isOk());
        mvc.perform(get("/transfers/{id}", reversal).with(bob::authorize)).andExpect(status().isOk());
        mvc.perform(get("/transfers/{id}", reversal).with(outsider::authorize)).andExpect(status().isNotFound());

        assertBalance(alice, source, "100.00");
        assertBalance(bob, destination, "20.00");
        assertThat(jdbc.sql("select count(*) from transfers where reversal_of_id = ?")
                .param(original).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("select count(*) from idempotency_keys where idempotency_key in (?, ?)")
                .params(alice.scopedKey(reversalKey), outsider.scopedKey(reversalKey)).query(Long.class).single())
                .isZero();
    }

    private String passwordHash(String user) {
        return jdbc.sql("select password_hash from ledger_users where id = ?")
                .param(UUID.fromString(user)).query(String.class).single();
    }

    private ResultActions register(String credentials) throws Exception {
        return mvc.perform(post("/users").contentType(MediaType.APPLICATION_JSON).content(credentials));
    }

    private ResultActions login(String credentials) throws Exception {
        return mvc.perform(post("/sessions").contentType(MediaType.APPLICATION_JSON).content(credentials));
    }

    private UUID openAccount(TestIdentity owner) throws Exception {
        return UUID.fromString(value(mvc.perform(post("/accounts").with(owner::authorize))
                .andExpect(status().isCreated()), "$.id"));
    }

    private ResultActions deposit(TestIdentity user, UUID target, String amount, String key) throws Exception {
        return mvc.perform(post("/deposits").with(user::authorize).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"accountId":"%s","amount":"%s"}
                        """.formatted(target, amount)));
    }

    private ResultActions transfer(TestIdentity user, UUID source, UUID target, String amount, String key)
            throws Exception {
        return mvc.perform(post("/transfers").with(user::authorize).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"fromAccountId":"%s","toAccountId":"%s","amount":"%s"}
                        """.formatted(source, target, amount)));
    }

    private ResultActions reverse(TestIdentity user, UUID transfer, String key) throws Exception {
        return mvc.perform(post("/transfers/{id}/reversals", transfer).with(user::authorize)
                .header("Idempotency-Key", key));
    }

    private void assertBalance(TestIdentity owner, UUID account, String balance) throws Exception {
        mvc.perform(get("/accounts/{id}", account).with(owner::authorize))
                .andExpect(status().isOk()).andExpect(jsonPath("$.balance").value(balance));
    }

    private static String value(ResultActions response, String path) throws Exception {
        return JsonPath.read(response.andReturn().getResponse().getContentAsString(), path);
    }

    private static String credentials(String username, String password) {
        return """
                {"username":"%s","password":"%s"}
                """.formatted(username, password);
    }

    private static String authorization(String credential) {
        return "Bearer".concat(" ").concat(credential);
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }
}
