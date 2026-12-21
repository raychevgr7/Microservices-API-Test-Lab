package dev.georgi.portfolio.inventory;

import io.grpc.Server;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

@Component
class GrpcServerLifecycle implements SmartLifecycle {
    private final InventoryGrpcEndpoint endpoint;
    private final int port;
    private volatile Server server;

    GrpcServerLifecycle(InventoryGrpcEndpoint endpoint, @Value("${inventory.grpc-port}") int port) {
        this.endpoint = endpoint;
        this.port = port;
    }

    @Override
    public void start() {
        try {
            server = NettyServerBuilder.forPort(port).addService(endpoint).build().start();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start Inventory gRPC server", exception);
        }
    }

    @Override
    public void stop() {
        if (server != null) {
            server.shutdown();
        }
    }

    @Override public boolean isRunning() { return server != null && !server.isShutdown(); }
    @Override public boolean isAutoStartup() { return true; }
    @Override public int getPhase() { return 0; }
    @Override public void stop(Runnable callback) { stop(); callback.run(); }
}
