package dev.portfolio.e2e;

import static org.junit.jupiter.api.Assertions.*;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

public class ProcessOutputIT {
    @Test void failingCommandKeepsABoundedDiagnosticTailWithoutBlocking() {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ProcessBuilder(java, "-cp", classpath, ProcessOutputIT.class.getName());
        IOException error = assertThrows(IOException.class, () -> ComposeEnvironment.command(Duration.ofSeconds(20), command));
        assertTrue(error.getMessage().contains("FAILURE_MARKER"));
        assertFalse(error.getMessage().contains("EARLY_MARKER"));
        assertTrue(error.getMessage().length() < 8100);
    }

    @Test void largeSuccessfulCommandIsNotSilentlyTruncated() {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ProcessBuilder(java, "-cp", classpath, ProcessOutputIT.class.getName(), "success");
        IOException error = assertThrows(IOException.class, () -> ComposeEnvironment.command(Duration.ofSeconds(20), command));
        assertTrue(error.getMessage().contains("exceeded the capture limit"));
    }

    @Test void outputReadFailureIsReported() {
        var brokenStream = new java.io.InputStream() {
            @Override public int read() throws IOException { throw new IOException("broken pipe"); }
        };
        ProcessOutput output = new ProcessOutput(brokenStream, null);
        IOException error = assertThrows(IOException.class, () -> output.await(Duration.ofSeconds(5)));
        assertEquals("broken pipe", error.getCause().getMessage());
    }

    @Test void failingComposeStartupReportsDiagnosticsWithoutTemporaryLogs() throws Exception {
        Path root = Files.createTempDirectory("e2e-missing-compose-");
        String project = "apitest" + UUID.randomUUID().toString().replace("-", "");
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        ProcessBuilder builder = new ProcessBuilder(java, "-Djava.io.tmpdir=" + root, "-cp", classpath,
                ComposeWatchdog.class.getName(), project, root.toString()).redirectErrorStream(true);
        ComposeEnvironment.configureEnvironment(builder, "disposable-test");
        Process watchdog = null;
        try {
            watchdog = builder.start();
            Process running = watchdog;
            ProcessOutput output = new ProcessOutput(running.getInputStream(), null);
            await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
                if (!running.isAlive() && output.finished()) throw new IllegalStateException("Watchdog exited: " + output.snapshot());
                assertTrue(output.snapshot().lines().anyMatch("UP_FAILED"::equals), "Waiting for Compose failure");
            });
            assertTrue(output.snapshot().contains("COMPOSE:"));
            assertTrue(output.snapshot().contains("docker-compose.yml"), "The underlying Compose error must remain visible");
            assertFalse(output.snapshot().lines().anyMatch("UP_SUCCEEDED"::equals));
            watchdog.getOutputStream().close();
            assertTrue(watchdog.waitFor(30, TimeUnit.SECONDS));
            try (var files = Files.list(root)) {
                assertTrue(files.noneMatch(path -> path.getFileName().toString().startsWith("compose-e2e-")));
            }
        } finally {
            if (watchdog != null && watchdog.isAlive()) watchdog.destroyForcibly().waitFor(15, TimeUnit.SECONDS);
            try (var files = Files.walk(root)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    public static void main(String[] args) {
        System.out.print("EARLY_MARKER" + "x".repeat(131072));
        if (args.length > 0) return;
        System.err.println("FAILURE_MARKER");
        System.exit(7);
    }
}
