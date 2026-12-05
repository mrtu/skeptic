package dev.joao.skeptic.ai.internal.runner;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * The per-run canary (DESIGN §7.4): a loopback TCP listener on an ephemeral port. Inside a working sandbox
 * nothing can connect to it. Each accepted connection is closed at once and reported.
 */
public final class CanaryListener implements AutoCloseable {
    private final ServerSocket server;
    private final Thread acceptor;

    private CanaryListener(ServerSocket server, Runnable onConnection) {
        this.server = server;
        this.acceptor = Thread.ofPlatform()
                .daemon()
                .name("skeptic-canary-" + server.getLocalPort())
                .start(() -> acceptLoop(onConnection));
    }

    /** Binds 127.0.0.1 on an ephemeral port. {@code onConnection} runs on the listener thread. */
    public static CanaryListener open(Runnable onConnection) throws IOException {
        ServerSocket server = new ServerSocket();
        server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 16);
        return new CanaryListener(server, onConnection);
    }

    public int port() {
        return server.getLocalPort();
    }

    private void acceptLoop(Runnable onConnection) {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                socket.setSoLinger(true, 0);
            } catch (IOException e) {
                if (server.isClosed()) {
                    return;
                }
                continue;
            }
            onConnection.run();
        }
    }

    @Override
    public void close() {
        try {
            server.close();
            acceptor.join(2000);
        } catch (IOException e) {
            // Closing a listener can't usefully fail
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
