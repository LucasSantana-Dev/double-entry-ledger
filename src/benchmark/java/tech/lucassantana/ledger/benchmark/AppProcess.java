package tech.lucassantana.ledger.benchmark;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The application under test, started as a child JVM from the packaged jar (ADR 0014), so its
 * threads, heap and CPU are its own and not the load generator's.
 */
final class AppProcess implements AutoCloseable {

    private static final Pattern MEASUREMENT =
            Pattern.compile("\"statistic\"\\s*:\\s*\"(\\w+)\"\\s*,\\s*\"value\"\\s*:\\s*([-0-9.Ee+]+)");

    /** JVM options replacing the phase 2 {@code -Xms1g -Xmx1g}, space-separated; empty keeps them. */
    static final String JVM_ARGS = System.getProperty("ledger.bench.app.jvm-args", "");
    /** Cores for the application, for example {@code 0,1}; empty leaves it unpinned as in phase 2. */
    static final String CPUS = System.getProperty("ledger.bench.app.cpus", "");

    private static final Pattern SESSION_TOKEN = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");

    private final Process process;
    private final Path log;
    private final HttpClient http = HttpClient.newHttpClient();
    final String baseUrl;
    private String sessionToken;

    /** Switches the admission filter off; the application turns it on by default (ADR 0033). */
    static final String ADMISSION_OFF = "--ledger.admission.max-concurrent=0";

    private AppProcess(Process process, Path log, int port) {
        this.process = process;
        this.log = log;
        this.baseUrl = "http://127.0.0.1:" + port;
    }

    /**
     * Starts the jar with the cell's settings and waits until it reports healthy. Admission control
     * (ADR 0033) stays off, so the phase 2 to 5 numbers remain comparable with the published ones.
     */
    static AppProcess start(Path jar, Cell cell, String jdbcUrl, String user, String password, Path log)
            throws IOException, InterruptedException {
        return start(jar, cell, jdbcUrl, user, password, log, List.of(), List.of(ADMISSION_OFF));
    }

    /**
     * As {@link #start(Path, Cell, String, String, String, Path)}, with extra JVM options (before
     * {@code -jar}) and extra application arguments (after the phase 2 ones, so they win).
     */
    static AppProcess start(Path jar, Cell cell, String jdbcUrl, String user, String password, Path log,
            List<String> jvmExtra, List<String> appExtra) throws IOException, InterruptedException {
        int port = freePort();
        String java = ProcessHandle.current().info().command().orElse("java");
        List<String> command = new ArrayList<>();
        boolean pinned = !CPUS.isBlank();
        // Phase 5 (ADR 0029): a simulated small machine. On Linux the process is pinned to the
        // given cores, and the JVM sizes its pools for that many CPUs.
        if (pinned && System.getProperty("os.name").toLowerCase().contains("linux")) {
            command.addAll(List.of("taskset", "-c", CPUS));
        }
        command.add(java);
        if (pinned) {
            command.add("-XX:ActiveProcessorCount=" + CPUS.split(",").length);
        }
        if (JVM_ARGS.isBlank()) {
            // Pinned so every cell runs the same JVM size; the heap metric is read against it.
            command.addAll(List.of("-Xms1g", "-Xmx1g"));
        } else {
            command.addAll(List.of(JVM_ARGS.trim().split("\\s+")));
        }
        command.addAll(jvmExtra);
        command.addAll(List.of(
                "-jar", jar.toString(),
                "--server.port=" + port,
                "--spring.datasource.url=" + jdbcUrl,
                "--spring.datasource.username=" + user,
                "--server.address=127.0.0.1",
                "--ledger.concurrency.strategy=" + cell.strategy(),
                "--spring.threads.virtual.enabled=" + cell.virtualThreads(),
                // The defaults, pinned: the thread grid's hypothesis rests on these two numbers (ADR 0012).
                "--spring.datasource.hikari.maximum-pool-size=10",
                "--server.tomcat.threads.max=200",
                "--management.endpoints.web.exposure.include=health,metrics",
                // Conflict aborts are counted by the retry counters; logging each one would add
                // I/O to exactly the strategies that abort, skewing the comparison.
                "--logging.level.org.hibernate.orm.jdbc.error=ERROR",
                // Phase 4 observability off, so the app runs as it did for the phase 2 numbers:
                // no spans or trace propagation, no OTLP push, no JDBC observation proxy, and
                // plain text console logs instead of ECS JSON.
                "--management.tracing.export.enabled=false",
                "--management.tracing.sampling.probability=0",
                "--management.otlp.metrics.export.enabled=false",
                "--jdbc.datasource-proxy.enabled=false",
                "--logging.structured.format.console="));
        command.addAll(appExtra);
        Files.createDirectories(log.getParent());
        ProcessBuilder builder = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().put("SPRING_DATASOURCE_PASSWORD", password);
        Process process = builder.start();
        AppProcess app = new AppProcess(process, log, port);
        try {
            app.awaitHealthy(Duration.ofSeconds(120));
            app.authenticate();
        } catch (RuntimeException | IOException | InterruptedException e) {
            app.close();
            throw e;
        }
        return app;
    }

    private void awaitHealthy(Duration timeout) throws InterruptedException, IOException {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            if (!process.isAlive()) {
                throw new IllegalStateException("application exited with " + process.exitValue() + ":\n" + tail());
            }
            try {
                if (get("/actuator/health").statusCode() == 200) {
                    return;
                }
            } catch (IOException notListeningYet) {
                // keep polling
            }
            Thread.sleep(250);
        }
        throw new IllegalStateException("application not healthy after " + timeout + ":\n" + tail());
    }

    HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return http.send(request(path).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> post(String path, String idempotencyKey, String json) throws IOException, InterruptedException {
        HttpRequest.Builder request = request(path)
                .header("Content-Type", "application/json")
                .POST(json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void authenticate() throws IOException, InterruptedException {
        byte[] random = new byte[24];
        new SecureRandom().nextBytes(random);
        String credentials = "{\"username\":\"benchmark-%s\",\"password\":\"%s\"}"
                .formatted(UUID.randomUUID(), HexFormat.of().formatHex(random));
        int registered = post("/users", null, credentials).statusCode();
        if (registered != 201) {
            throw new IllegalStateException("benchmark registration answered " + registered);
        }
        HttpResponse<String> session = post("/sessions", null, credentials);
        Matcher token = SESSION_TOKEN.matcher(session.body());
        if (session.statusCode() != 200 || !token.find()) {
            throw new IllegalStateException("benchmark login did not return a session, status " + session.statusCode());
        }
        sessionToken = token.group(1);
    }

    HttpRequest.Builder request(String path) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path));
        return sessionToken == null ? request : request.header("Authorization", authorization());
    }

    String authorization() {
        return "Bearer " + sessionToken;
    }

    /**
     * One statistic of an Actuator metric, for example {@code COUNT} or {@code VALUE}. Returns 0
     * when the metric has no data yet (Actuator answers 404 for a tag value never seen).
     *
     * @param tags {@code key:value} pairs
     */
    double metric(String name, String statistic, String... tags) throws IOException, InterruptedException {
        StringBuilder path = new StringBuilder("/actuator/metrics/").append(name);
        for (int i = 0; i < tags.length; i++) {
            path.append(i == 0 ? '?' : '&').append("tag=").append(tags[i]);
        }
        HttpResponse<String> response = get(path.toString());
        if (response.statusCode() == 404) {
            return 0;
        }
        if (response.statusCode() != 200) {
            throw new IllegalStateException(path + " answered " + response.statusCode());
        }
        Matcher m = MEASUREMENT.matcher(response.body());
        while (m.find()) {
            if (m.group(1).equals(statistic)) {
                return Double.parseDouble(m.group(2));
            }
        }
        throw new IllegalStateException(path + " has no " + statistic + ": " + response.body());
    }

    /** Every statistic of an Actuator metric, or an empty map when the metric has no data yet. */
    Map<String, Double> measurements(String name, Duration timeout) throws IOException, InterruptedException {
        HttpResponse<String> response = http.send(request("/actuator/metrics/" + name)
                .timeout(timeout).GET().build(), HttpResponse.BodyHandlers.ofString());
        Map<String, Double> values = new HashMap<>();
        if (response.statusCode() == 200) {
            Matcher m = MEASUREMENT.matcher(response.body());
            while (m.find()) {
                values.put(m.group(1), Double.parseDouble(m.group(2)));
            }
        }
        return values;
    }

    /** False once the application process has exited, for example after running out of memory. */
    boolean alive() {
        return process.isAlive();
    }

    String tail() throws IOException {
        List<String> lines = Files.readAllLines(log);
        return String.join("\n", lines.subList(Math.max(0, lines.size() - 40), lines.size()));
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    @Override
    public void close() throws InterruptedException {
        process.destroy();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor(30, TimeUnit.SECONDS);
        }
    }
}
