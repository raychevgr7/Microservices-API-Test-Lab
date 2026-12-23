package dev.portfolio.e2e;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.function.Consumer;

/** Continuously drains a process pipe while keeping a bounded diagnostic tail in memory. */
final class ProcessOutput {
    private static final int LIMIT = 65536;
    private final StringBuilder tail = new StringBuilder();
    private final InputStream input;
    private final Thread reader;
    private boolean truncated;
    private volatile IOException failure;

    ProcessOutput(InputStream input, Consumer<String> lineConsumer) {
        this.input = input;
        reader = Thread.ofVirtual().start(() -> read(lineConsumer));
    }

    private void read(Consumer<String> lineConsumer) {
        StringBuilder line = new StringBuilder();
        boolean tooLong = false;
        try (var source = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            char[] chars = new char[4096];
            int count;
            while ((count = source.read(chars)) != -1) {
                synchronized (tail) {
                    tail.append(chars, 0, count);
                    if (tail.length() > LIMIT) {
                        truncated = true;
                        tail.delete(0, tail.length() - LIMIT);
                    }
                }
                if (lineConsumer == null) continue;
                for (int i = 0; i < count; i++) {
                    char c = chars[i];
                    if (c == '\n') {
                        if (!tooLong) lineConsumer.accept(line.toString().stripTrailing());
                        line.setLength(0);
                        tooLong = false;
                    } else if (!tooLong && line.length() < 128) {
                        line.append(c);
                    } else {
                        tooLong = true;
                    }
                }
            }
        } catch (IOException e) {
            failure = e;
        }
    }

    String snapshot() {
        synchronized (tail) { return tail.toString(); }
    }

    boolean truncated() {
        synchronized (tail) { return truncated; }
    }

    boolean finished() { return !reader.isAlive(); }

    void await(Duration timeout) throws InterruptedException, IOException {
        reader.join(timeout.toMillis());
        if (reader.isAlive()) {
            try { input.close(); } catch (IOException ignored) { }
            reader.join(1000);
            throw new IOException("Timed out reading process output");
        }
        if (failure != null) throw new IOException("Could not read process output", failure);
    }
}
