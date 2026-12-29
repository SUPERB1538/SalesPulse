package com.insurepulse.knowledge;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.zip.ZipInputStream;

import org.springframework.http.HttpStatus;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/** Bounded format checks only. Unscanned originals remain quarantined. */
record Upload(String filename, String mediaType, byte[] bytes, String sha256) {
    static Upload read(MultipartFile file) {
        String name = file.getOriginalFilename();
        if (name == null || name.isBlank() || name.length() > 180 || !name.equals(name.strip())
                || name.matches(".*[\\\\/:].*") || name.chars().anyMatch(Character::isISOControl)
                || name.lastIndexOf('.') < 1 || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        if (file.getSize() > 10 * 1024 * 1024) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        }
        try {
            byte[] bytes = file.getBytes();
            String type = switch (name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)) {
                case "txt" -> {
                    var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
                    if (text.isEmpty() || text.chars().anyMatch(c -> Character.isISOControl(c)
                            && !Character.isWhitespace(c))) throw unsupported();
                    yield "text/plain";
                }
                case "pdf" -> {
                    String header = new String(bytes, 0, Math.min(bytes.length, 8), StandardCharsets.US_ASCII);
                    int tail = Math.min(bytes.length, 1024);
                    if (!header.startsWith("%PDF-") || !new String(bytes, bytes.length - tail, tail,
                            StandardCharsets.US_ASCII).contains("%%EOF")) throw unsupported();
                    yield "application/pdf";
                }
                case "docx" -> {
                    checkDocx(bytes);
                    yield "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
                }
                default -> throw unsupported();
            };
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            return new Upload(name, type, bytes, hash);
        } catch (IOException | IllegalArgumentException e) {
            throw unsupported();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void checkDocx(byte[] bytes) throws IOException {
        var names = new HashSet<String>();
        byte[] buffer = new byte[8192];
        int remaining = 50 * 1024 * 1024;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String path = entry.getName();
                if (!names.add(path) || names.size() > 2048 || path.startsWith("/") || path.contains("../")
                        || path.contains("\\") || path.toLowerCase(Locale.ROOT).endsWith("vbaproject.bin")) {
                    throw unsupported();
                }
                for (int n; (n = zip.read(buffer)) != -1;) {
                    remaining -= n;
                    if (remaining < 0) throw unsupported();
                }
            }
        }
        if (!names.contains("[Content_Types].xml") || !names.contains("word/document.xml")) throw unsupported();
    }

    private static ResponseStatusException unsupported() {
        return new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
    }
}
