package dev.portfolio.e2e;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** Verifies cleanup when the JVM that created Docker resources cannot run an @AfterAll hook. */
public class CleanupOnTerminationIT {
    @Test void watchdogStopsComposeBeforeCleaningUpWhenStartupIsInterrupted() throws Exception {
        String controlVolume = "apitest" + UUID.randomUUID().toString().replace("-", "");
        String javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path childTemp = Files.createTempDirectory("e2e-crash-probe-");
        Process child = null;
        String project = null;
        AtomicReference<String> projectRef = new AtomicReference<>();
        try {
            ComposeEnvironment.registerCleanup(controlVolume);
            docker("volume", "create", "--label", "com.docker.compose.project=" + controlVolume, controlVolume);
            child = new ProcessBuilder(javaExecutable, "-Djava.io.tmpdir=" + childTemp, "-cp", classpath, getClass().getName(), "startup")
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start();
            Process probe = child;
            ProcessOutput output = new ProcessOutput(probe.getInputStream(), null);
            AtomicReference<ProcessHandle> watchdogRef = new AtomicReference<>();
            await().atMost(Duration.ofSeconds(180)).pollInterval(Duration.ofMillis(100)).untilAsserted(() -> {
                if (!probe.isAlive()) throw new IllegalStateException("Startup probe exited: " + output.snapshot());
                var match = Pattern.compile("PROJECT=(apitest[0-9a-f]{32})").matcher(output.snapshot());
                assertTrue(match.find(), "Waiting for the isolated project name");
                String name = match.group(1);
                projectRef.set(name);
                watchdogRef.set(probe.children().filter(p -> p.info().command().orElse("")
                        .toLowerCase(java.util.Locale.ROOT).endsWith(java.io.File.separator + (System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows") ? "java.exe" : "java")))
                        .findFirst().orElse(null));
                assertTrue(watchdogRef.get() != null, "Waiting for the cleanup watchdog");
                assertTrue(output.snapshot().contains("E2E_COMPOSE_STARTED " + name), "Waiting for Compose startup");
            });
            project = projectRef.get();
            ProcessHandle watcher = watchdogRef.get();
            child.destroyForcibly();
            assertTrue(child.waitFor(15, TimeUnit.SECONDS), "Startup probe did not terminate");
            await().atMost(Duration.ofSeconds(180)).pollInterval(Duration.ofMillis(250))
                    .untilAsserted(() -> assertTrue(!watcher.isAlive(), "Cleanup watchdog did not finish"));
            String filter = "label=com.docker.compose.project=" + project;
            await().atMost(Duration.ofSeconds(75)).during(Duration.ofSeconds(12)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> {
                assertTrue(docker("ps", "-aq", "--filter", filter).isBlank(), "Container was not cleaned up");
                assertTrue(docker("volume", "ls", "-q", "--filter", filter).isBlank(), "Volume was not cleaned up");
                assertTrue(docker("network", "ls", "-q", "--filter", filter).isBlank(), "Network was not cleaned up");
                assertTrue(docker("images", "-q", "--filter", filter).isBlank(), "Image was not cleaned up");
            });
            assertTrue(docker("volume", "ls", "-q", "--filter", "label=com.docker.compose.project=" + controlVolume)
                    .contains(controlVolume), "An unrelated volume was removed");
            try (var files = Files.walk(childTemp)) {
                assertTrue(files.filter(Files::isRegularFile).noneMatch(path -> path.getFileName().toString().endsWith(".log")),
                        "Compose diagnostics were left in the stopped JVM's temporary directory");
            }
        } finally {
            if (child != null && child.isAlive()) child.destroyForcibly().waitFor(15, TimeUnit.SECONDS);
            if (project == null) project = projectRef.get();
            if (project != null) {
                Path root = Path.of(System.getProperty("user.dir")).toAbsolutePath().getParent();
                ProcessBuilder cleanup = ComposeEnvironment.composeBuilder(root, project,
                        "down", "--volumes", "--remove-orphans", "--rmi", "local");
                ComposeEnvironment.configureEnvironment(cleanup, "disposable-cleanup");
                try { ComposeEnvironment.command(Duration.ofMinutes(2), cleanup); } catch (Exception ignored) { }
            }
            dockerIgnoreFailure("volume", "rm", controlVolume);
            try (var files = Files.walk(childTemp)) {
                for (Path path : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    @Test void reaperRemovesOnlyTheTerminatedTestsResources() throws Exception {
        String project = "apitest" + UUID.randomUUID().toString().replace("-", "");
        String controlVolume = "apitest" + UUID.randomUUID().toString().replace("-", "");
        String javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process child = null;
        try {
            ComposeEnvironment.registerCleanup(controlVolume);
            docker("volume", "create", "--label", "com.docker.compose.project=" + controlVolume, controlVolume);
            child = new ProcessBuilder(javaExecutable, "-cp", classpath, getClass().getName(), project)
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start();
            Process probe = child;
            ProcessOutput output = new ProcessOutput(probe.getInputStream(), null);
            await().atMost(Duration.ofSeconds(180)).untilAsserted(() -> {
                if (!probe.isAlive()) throw new IllegalStateException("Cleanup probe exited: " + output.snapshot());
                assertTrue(output.snapshot().contains("CLEANUP_PROBE_READY"), "Waiting for cleanup probe");
            });
            child.destroyForcibly();
            assertTrue(child.waitFor(15, TimeUnit.SECONDS), "Cleanup probe did not terminate");
            String filter = "label=com.docker.compose.project=" + project;
            await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofSeconds(1)).untilAsserted(() -> {
                assertTrue(docker("ps", "-aq", "--filter", filter).isBlank(), "Container was not cleaned up");
                assertTrue(docker("volume", "ls", "-q", "--filter", filter).isBlank(), "Volume was not cleaned up");
                assertTrue(docker("network", "ls", "-q", "--filter", filter).isBlank(), "Network was not cleaned up");
            });
            assertTrue(docker("volume", "ls", "-q", "--filter", "label=com.docker.compose.project=" + controlVolume)
                    .contains(controlVolume), "An unrelated volume was removed");
        } finally {
            if (child != null && child.isAlive()) child.destroyForcibly().waitFor(15, TimeUnit.SECONDS);
            // These names are generated by this test; cleanup is safe even if Ryuk already removed them.
            dockerIgnoreFailure("rm", "-f", project + "-probe");
            dockerIgnoreFailure("volume", "rm", project + "-data");
            dockerIgnoreFailure("network", "rm", project + "-network");
            dockerIgnoreFailure("volume", "rm", controlVolume);
        }
    }

    public static void main(String[] args) throws Exception {
        if ("startup".equals(args[0])) {
            try (ComposeEnvironment environment = new ComposeEnvironment()) {
                System.out.println("PROJECT=" + environment.project());
                System.out.flush();
                environment.start();
                Thread.sleep(Duration.ofMinutes(2));
            }
            return;
        }
        String project = args[0];
        ComposeEnvironment.registerCleanup(project);
        String label = "com.docker.compose.project=" + project;
        docker("volume", "create", "--label", label, project + "-data");
        docker("network", "create", "--label", label, project + "-network");
        try { docker("image", "inspect", "postgres:17-alpine"); }
        catch (IllegalStateException missingImage) { docker("pull", "postgres:17-alpine"); }
        docker("create", "--name", project + "-probe", "--label", label, "postgres:17-alpine");
        System.out.println("CLEANUP_PROBE_READY");
        System.out.flush();
        Thread.sleep(Duration.ofMinutes(2));
    }

    private static String docker(String... args) throws Exception {
        String[] command = new String[args.length + 1];
        command[0] = "docker";
        System.arraycopy(args, 0, command, 1, args.length);
        try {
            return ComposeEnvironment.command(Duration.ofMinutes(2), new ProcessBuilder(command)).trim();
        } catch (java.io.IOException error) { throw new IllegalStateException("Docker command failed", error); }
    }

    private static void dockerIgnoreFailure(String... args) {
        try { docker(args); } catch (Exception ignored) { }
    }
}
