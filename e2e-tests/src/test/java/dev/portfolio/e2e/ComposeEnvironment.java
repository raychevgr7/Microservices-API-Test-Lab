package dev.portfolio.e2e;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.utility.ResourceReaper;

/** A disposable Compose project; it never uses the developer's Compose project or credentials. */
final class ComposeEnvironment implements AutoCloseable {
    private static final List<Socket> REAPER_CONNECTIONS = new CopyOnWriteArrayList<>();
    private final String project = "apitest" + UUID.randomUUID().toString().replace("-", "");
    private final Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath().getParent();
    private final String password = "local-test-" + UUID.randomUUID();
    private final Set<String> watchdogSignals = ConcurrentHashMap.newKeySet();
    private Process watchdog;
    private ProcessOutput watchdogOutput;

    void start() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        ProcessBuilder builder = new ProcessBuilder(java, "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                "-cp", classpath, ComposeWatchdog.class.getName(), project, root.toString()).redirectError(ProcessBuilder.Redirect.INHERIT);
        configureEnvironment(builder, password);
        try {
            watchdog = builder.start();
            watchdogOutput = new ProcessOutput(watchdog.getInputStream(), line -> {
                if (line.equals("UP_STARTED") || line.equals("UP_SUCCEEDED") || line.equals("UP_FAILED")) watchdogSignals.add(line);
            });
            awaitMarker("UP_STARTED", Duration.ofMinutes(2));
            System.out.println("E2E_COMPOSE_STARTED " + project);
            System.out.flush();
            awaitMarker("UP_SUCCEEDED", Duration.ofMinutes(9));
        } catch (Exception e) {
            try { close(); } catch (Exception cleanup) { e.addSuppressed(cleanup); }
            throw e;
        }
    }

    static void registerCleanup(String project) throws Exception {
        validateProject(project);
        if (Boolean.parseBoolean(System.getenv("TESTCONTAINERS_RYUK_DISABLED"))) {
            throw new IllegalStateException("E2E tests require the Testcontainers resource reaper for cleanup");
        }
        ResourceReaper.instance().getLabels(); // Starts Ryuk and waits for its initial connection.
        String container = "testcontainers-ryuk-" + DockerClientFactory.SESSION_ID;
        String address = command(Duration.ofSeconds(20), new ProcessBuilder("docker", "port", container, "8080/tcp"))
                .lines().findFirst().orElseThrow(() -> new IOException("Ryuk has no mapped port"));
        int port = Integer.parseInt(address.substring(address.lastIndexOf(':') + 1).trim());
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(DockerClientFactory.instance().dockerHostIpAddress(), port), 10000);
            socket.setSoTimeout(10000);
            String filter = "label=" + URLEncoder.encode("com.docker.compose.project=" + project, StandardCharsets.UTF_8) + "\n";
            socket.getOutputStream().write(filter.getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
            String reply = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)).readLine();
            if (!"ACK".equals(reply)) throw new IOException("Ryuk did not acknowledge the project cleanup filter");
            REAPER_CONNECTIONS.add(socket); // Keep the connection open for the life of this JVM.
        } catch (Exception e) {
            socket.close();
            throw e;
        }
    }

    String password() { return password; }
    String project() { return project; }

    String url(String service) throws Exception {
        String address = compose(Duration.ofSeconds(15), "port", service, "8080").trim();
        int separator = address.lastIndexOf(':');
        if (separator < 0) throw new IllegalStateException("No published port for " + service);
        int port = Integer.parseInt(address.substring(separator + 1));
        return "http://127.0.0.1:" + port;
    }

    String sql(String statement) throws Exception {
        return compose(Duration.ofSeconds(20), "exec", "-T", "postgres", "psql", "-v", "ON_ERROR_STOP=1",
                "-U", "postgres", "-d", "microservices_lab", "-At", "-c", statement).trim();
    }

    @Override public void close() throws Exception {
        if (watchdog != null) {
            watchdog.getOutputStream().close(); // EOF also occurs if the test JVM is terminated.
            if (!watchdog.waitFor(210, TimeUnit.SECONDS)) {
                watchdog.destroyForcibly();
                throw new IOException("Compose cleanup watchdog timed out");
            }
            watchdogOutput.await(Duration.ofSeconds(10));
            if (watchdog.exitValue() != 0) throw new IOException("Compose watchdog failed:\n" + tail(watchdogOutput.snapshot()));
            watchdog = null;
        }
    }

    private String compose(Duration timeout, String... args) throws Exception {
        ProcessBuilder builder = composeBuilder(root, project, args);
        configureEnvironment(builder, password);
        return command(timeout, builder);
    }

    static ProcessBuilder composeBuilder(Path root, String project, String... args) {
        validateProject(project);
        List<String> command = new ArrayList<>(List.of("docker", "compose", "-p", project,
                "-f", root.resolve("infrastructure/docker-compose.yml").toString(),
                "-f", root.resolve("e2e-tests/src/test/resources/docker-compose.e2e.yml").toString()));
        command.addAll(List.of(args));
        return new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
    }

    static void configureEnvironment(ProcessBuilder builder, String password) {
        Map<String, String> env = builder.environment();
        for (String name : List.of("POSTGRES_SUPERUSER_PASSWORD", "ORDERS_MIGRATOR_PASSWORD", "ORDERS_DB_PASSWORD",
                "INVENTORY_MIGRATOR_PASSWORD", "INVENTORY_DB_PASSWORD", "NOTIFICATIONS_MIGRATOR_PASSWORD",
                "NOTIFICATIONS_DB_PASSWORD", "KEYCLOAK_ADMIN_PASSWORD", "E2E_TEST_USER_PASSWORD")) env.put(name, password);
        env.put("KEYCLOAK_ADMIN_USERNAME", "e2e-admin");
        env.put("KEYCLOAK_BOOTSTRAP_MAX_ATTEMPTS", "60");
    }

    static String command(Duration timeout, ProcessBuilder builder) throws Exception {
        Process process = builder.redirectErrorStream(true).start();
        ProcessOutput output = new ProcessOutput(process.getInputStream(), null);
        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            ComposeWatchdog.terminateTree(process.toHandle());
            IOException error = new IOException("Command timed out:\n" + tail(output.snapshot()));
            try { output.await(Duration.ofSeconds(10)); } catch (IOException readError) { error.addSuppressed(readError); }
            throw error;
        }
        output.await(Duration.ofSeconds(10));
        String text = output.snapshot();
        if (process.exitValue() != 0) throw new IOException("Command failed:\n" + tail(text));
        if (output.truncated()) throw new IOException("Command output exceeded the capture limit");
        return text;
    }

    private void awaitMarker(String marker, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (watchdogSignals.contains("UP_FAILED")) throw new IOException("Compose startup failed:\n" + tail(watchdogOutput.snapshot()));
            if (watchdogSignals.contains(marker)) return;
            if (!watchdog.isAlive() && watchdogOutput.finished())
                throw new IOException("Compose startup failed:\n" + tail(watchdogOutput.snapshot()));
            Thread.sleep(200);
        }
        throw new IOException("Compose startup watchdog timed out:\n" + tail(watchdogOutput.snapshot()));
    }

    static String tail(String text) {
        return text.substring(Math.max(0, text.length() - 8000));
    }

    static void validateProject(String project) {
        if (!project.matches("apitest[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid test project name");
    }
}
