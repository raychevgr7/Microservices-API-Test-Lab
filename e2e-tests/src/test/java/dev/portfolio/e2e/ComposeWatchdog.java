package dev.portfolio.e2e;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;

/** Owns Compose and remains alive until the test JVM closes its pipe or exits. */
public final class ComposeWatchdog {
    public static void main(String[] args) throws Exception {
        String project = args[0];
        Path root = Path.of(args[1]);
        ComposeEnvironment.validateProject(project);
        ComposeEnvironment.registerCleanup(project); // Waits for the project filter ACK before starting Compose.
        Process up = null;
        try {
            ProcessBuilder builder = ComposeEnvironment.composeBuilder(root, project,
                    "up", "-d", "--build", "--wait", "--wait-timeout", "240");
            String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
            boolean windows = os.contains("windows");
            if (!windows && !os.contains("linux")) throw new IllegalStateException("E2E watchdog supports Windows and Linux");
            if (!windows) builder.command().add(0, "setsid"); // A separate Linux process group can be stopped atomically.
            up = builder.start();
            System.out.println("UP_STARTED");
            System.out.flush();
            Process running = up;
            Thread output = Thread.ofVirtual().start(() -> {
                try (var stream = running.getInputStream()) {
                    stream.transferTo(System.err);
                } catch (IOException e) {
                    System.err.println("Could not read Compose output: " + e.getMessage());
                }
            });
            AtomicReference<Throwable> stopFailure = new AtomicReference<>();
            Thread parentMonitor = Thread.ofVirtual().start(() -> {
                try { System.in.read(); } catch (IOException ignored) { }
                try { stopCompose(running, windows); } catch (Exception e) { stopFailure.set(e); }
            });
            if (!up.waitFor(8, TimeUnit.MINUTES)) {
                stopCompose(up, windows);
                output.join(10000);
                reportFailure("Compose startup timed out");
            } else if (up.exitValue() != 0) {
                output.join(10000);
                reportFailure("Compose returned " + up.exitValue());
            } else {
                output.join(10000);
                System.out.println("UP_SUCCEEDED");
            }
            System.out.flush();
            parentMonitor.join();
            if (stopFailure.get() != null) throw new IOException("Could not stop Compose", stopFailure.get());
        } finally {
            if (up != null) terminateTree(up.toHandle());
            ComposeEnvironment.command(Duration.ofMinutes(2), ComposeEnvironment.composeBuilder(root, project,
                    "down", "--volumes", "--remove-orphans", "--rmi", "local"));
        }
    }

    private static void reportFailure(String reason) {
        System.err.println();
        System.err.println("COMPOSE: " + reason);
        System.out.println("UP_FAILED");
    }

    static void terminateTree(ProcessHandle root) {
        List<ProcessHandle> descendants = root.descendants().toList();
        root.destroyForcibly(); // Stop the creator before terminating its existing children.
        descendants.forEach(ProcessHandle::destroyForcibly);
        for (ProcessHandle child : descendants) {
            try { child.onExit().get(15, TimeUnit.SECONDS); } catch (Exception ignored) { }
        }
        try { root.onExit().get(15, TimeUnit.SECONDS); } catch (Exception ignored) { }
    }

    private static synchronized void stopCompose(Process process, boolean windows) throws Exception {
        if (!process.isAlive()) return;
        Process killer = (windows
                ? new ProcessBuilder("taskkill", "/PID", Long.toString(process.pid()), "/T", "/F")
                : new ProcessBuilder("kill", "-KILL", "--", "-" + process.pid()))
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if (!killer.waitFor(20, TimeUnit.SECONDS)) {
            killer.destroyForcibly();
            throw new IOException("Timed out stopping Compose's process group");
        }
        terminateTree(process.toHandle());
        if (process.isAlive()) throw new IOException("Compose did not stop");
    }
}
