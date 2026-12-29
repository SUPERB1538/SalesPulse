package com.insurepulse.knowledge;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VirusScannerTest {
    private boolean scan(String reply) throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var peer = CompletableFuture.runAsync(() -> {
                try (var socket = listener.accept()) {
                    var in = new DataInputStream(socket.getInputStream());
                    assertThat(in.readNBytes(10)).isEqualTo("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
                    assertThat(in.readInt()).isEqualTo(65536);
                    in.skipNBytes(65536);
                    assertThat(in.readInt()).isEqualTo(3);
                    in.skipNBytes(3);
                    assertThat(in.readInt()).isZero();
                    socket.getOutputStream().write(reply.getBytes(StandardCharsets.US_ASCII));
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            });
            try {
                return new VirusScanner(listener.getLocalPort()).clean(new byte[65539]);
            } finally {
                peer.join();
            }
        }
    }

    @Test
    void acceptsOnlyCompleteCleanReplies() throws Exception {
        assertThat(scan("stream: OK\0")).isTrue();
        assertThat(scan("stream: test-signature FOUND\0")).isFalse();
        assertThatThrownBy(() -> scan("stream: OK")).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> scan("stream: ERROR\0")).isInstanceOf(IOException.class);
    }
}
