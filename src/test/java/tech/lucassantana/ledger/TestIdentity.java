package tech.lucassantana.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.Filter;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.WebApplicationContext;

/** Registers a fresh disposable user and opens a real session for each HTTP test. */
public final class TestIdentity {

    private final UUID id;
    private final String credential;

    private TestIdentity(String body) {
        id = UUID.fromString(JsonPath.read(body, "$.userId"));
        credential = JsonPath.read(body, "$.token");
        assertThat(credential != null && !credential.isBlank()).as("session credential received").isTrue();
    }

    public static MockMvc mvc(WebApplicationContext context) {
        return MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    public static TestIdentity create(MockMvc mvc) throws Exception {
        String credentials = credentials();
        mockPost(mvc, "/users", credentials, 201);
        return new TestIdentity(mockPost(mvc, "/sessions", credentials, 200));
    }

    public static TestIdentity create(RestClient app) {
        String credentials = credentials();
        livePost(app, "/users", credentials, 201);
        return new TestIdentity(livePost(app, "/sessions", credentials, 200));
    }

    public UUID id() {
        return id;
    }

    public String authorization() {
        return "Bearer".concat(" ").concat(credential);
    }

    public MockHttpServletRequest authorize(MockHttpServletRequest request) {
        request.addHeader(HttpHeaders.AUTHORIZATION, authorization());
        return request;
    }

    public RestClient authenticate(RestClient app) {
        return app.mutate().defaultHeader(HttpHeaders.AUTHORIZATION, authorization()).build();
    }

    public String scopedKey(String key) {
        return id + ":" + key;
    }

    private static String credentials() {
        return """
                {"username":"test_%s","password":"%s"}
                """.formatted(UUID.randomUUID(), UUID.randomUUID());
    }

    private static String mockPost(MockMvc mvc, String path, String credentials, int expectedStatus) throws Exception {
        var response = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(credentials))
                .andReturn().getResponse();
        assertThat(response.getStatus()).as("%s status", path).isEqualTo(expectedStatus);
        return response.getContentAsString();
    }

    private static String livePost(RestClient app, String path, String credentials, int expectedStatus) {
        return app.post().uri(path).contentType(MediaType.APPLICATION_JSON).body(credentials)
                .exchange((request, response) -> {
                    assertThat(response.getStatusCode().value()).as("%s status", path).isEqualTo(expectedStatus);
                    return new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8);
                });
    }
}
