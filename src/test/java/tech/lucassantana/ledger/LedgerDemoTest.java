package tech.lucassantana.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.client.RestClient;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "spring.main.banner-mode=off",
        "logging.level.root=WARN"
})
@Import(TestcontainersConfiguration.class)
@DirtiesContext
class LedgerDemoTest {

    @LocalServerPort
    private int port;

    @Test
    void demoChecksBalancesAfterReplayAndRejection() throws Exception {
        try (HttpClient http = HttpClient.newHttpClient()) {
            RestClient app = RestClient.create("http://127.0.0.1:" + port);
            TestIdentity alice = TestIdentity.create(app);
            TestIdentity bob = TestIdentity.create(app);
            UUID accountA = openAccount(http, alice);
            UUID accountB = openAccount(http, bob);
            assertThat(accountB).isNotEqualTo(accountA);
            System.out.println("Opened two accounts with 0.00 each.");

            HttpResponse<String> deposit = send(http, write("/deposits", alice, UUID.randomUUID(), """
                    {"accountId":"%s","amount":"100.00"}
                    """.formatted(accountA)), 201);
            assertThat(JsonPath.<String>read(deposit.body(), "$.amount")).isEqualTo("100.00");
            System.out.println("Deposited 100.00 into account A.");

            String transferBody = """
                    {"fromAccountId":"%s","toAccountId":"%s","amount":"30.00"}
                    """.formatted(accountA, accountB);
            HttpRequest transfer = write("/transfers", alice, UUID.randomUUID(), transferBody);
            HttpResponse<String> first = send(http, transfer, 201);
            UUID transferId = UUID.fromString(JsonPath.read(first.body(), "$.id"));
            assertTransfer(first.body(), accountA, accountB, "30.00");
            assertThat(first.headers().firstValue("Idempotent-Replayed")).isEmpty();
            System.out.println("Transferred 30.00 from account A to account B.");

            HttpResponse<String> replay = send(http, transfer, 201);
            assertThat(replay.headers().firstValue("Idempotent-Replayed")).contains("true");
            assertThat(JsonPath.<String>read(replay.body(), "$.id")).isEqualTo(transferId.toString());
            assertTransfer(replay.body(), accountA, accountB, "30.00");
            System.out.println("Replayed the same transfer (Idempotent-Replayed: true).");

            HttpResponse<String> declined = send(http, write("/transfers", alice, UUID.randomUUID(), """
                    {"fromAccountId":"%s","toAccountId":"%s","amount":"71.00"}
                    """.formatted(accountA, accountB)), 422);
            assertThat(JsonPath.<String>read(declined.body(), "$.type"))
                    .isEqualTo("/problems/insufficient-funds");
            System.out.println("Rejected overspending (HTTP 422).");

            assertBalance(http, alice, accountA, "70.00");
            assertBalance(http, bob, accountB, "30.00");
            System.out.println("Final balances: account A 70.00, account B 30.00.");
        }
    }

    private static void assertTransfer(String body, UUID from, UUID to, String amount) {
        assertThat(JsonPath.<String>read(body, "$.fromAccountId")).isEqualTo(from.toString());
        assertThat(JsonPath.<String>read(body, "$.toAccountId")).isEqualTo(to.toString());
        assertThat(JsonPath.<String>read(body, "$.amount")).isEqualTo(amount);
    }

    private UUID openAccount(HttpClient http, TestIdentity identity) throws IOException, InterruptedException {
        HttpResponse<String> response = send(http, request("/accounts", identity)
                .POST(HttpRequest.BodyPublishers.noBody()).build(), 201);
        assertThat(JsonPath.<String>read(response.body(), "$.balance")).isEqualTo("0.00");
        return UUID.fromString(JsonPath.read(response.body(), "$.id"));
    }

    private void assertBalance(HttpClient http, TestIdentity identity, UUID account, String expected)
            throws IOException, InterruptedException {
        HttpResponse<String> response = send(http, request("/accounts/" + account, identity).GET().build(), 200);
        assertThat(JsonPath.<String>read(response.body(), "$.balance")).as("balance of %s", account)
                .isEqualTo(expected);
    }

    private HttpRequest write(String path, TestIdentity identity, UUID key, String json) {
        return request(path, identity).header("Content-Type", "application/json")
                .header("Idempotency-Key", key.toString())
                .POST(HttpRequest.BodyPublishers.ofString(json)).build();
    }

    private HttpRequest.Builder request(String path, TestIdentity identity) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", identity.authorization())
                .timeout(Duration.ofSeconds(10));
    }

    private static HttpResponse<String> send(HttpClient http, HttpRequest request, int status)
            throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s returned %s", request.method(), request.uri(), response.body())
                .isEqualTo(status);
        return response;
    }
}
