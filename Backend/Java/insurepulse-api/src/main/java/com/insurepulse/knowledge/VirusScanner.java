package com.insurepulse.knowledge;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class VirusScanner {
    private final int port;

    VirusScanner(@Value("${CLAMD_PORT:3310}") int port) {
        this.port = port;
    }

    // The unencrypted clamd protocol is restricted to the local host.
    boolean clean(byte[] bytes) throws IOException {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 2000);
            socket.setSoTimeout(30000);
            var out = new DataOutputStream(socket.getOutputStream());
            out.writeBytes("zINSTREAM\0");
            for (int offset = 0; offset < bytes.length; offset += 65536) {
                int length = Math.min(65536, bytes.length - offset);
                out.writeInt(length);
                out.write(bytes, offset, length);
            }
            out.writeInt(0);
            out.flush();
            var reply = new ByteArrayOutputStream();
            var in = socket.getInputStream();
            while (reply.size() < 1024) {
                int ch = in.read();
                if (ch < 0) break;
                if (ch == 0) {
                    String result = reply.toString(StandardCharsets.US_ASCII);
                    if (result.equals("stream: OK")) return true;
                    if (result.startsWith("stream: ") && result.endsWith(" FOUND")) return false;
                    break;
                }
                reply.write(ch);
            }
            throw new IOException("No definitive antivirus result");
        }
    }
}
