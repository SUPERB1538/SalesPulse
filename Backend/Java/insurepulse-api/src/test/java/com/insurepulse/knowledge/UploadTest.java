package com.insurepulse.knowledge;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UploadTest {
    private Upload read(String name, byte[] bytes) {
        return Upload.read(new MockMultipartFile("file", name, "application/octet-stream", bytes));
    }

    private byte[] zip(String... entries) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var stream = new ZipOutputStream(bytes)) {
            for (String name : entries) {
                stream.putNextEntry(new ZipEntry(name));
                stream.write("<test/>".getBytes(StandardCharsets.UTF_8));
                stream.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    @Test
    void recognizesSupportedContainersWithoutTrustingTheBrowserMimeType() throws IOException {
        assertThat(read("投保须知.TXT", "保险".getBytes(StandardCharsets.UTF_8)).mediaType()).isEqualTo("text/plain");
        assertThat(read("a.pdf", "%PDF-1.7\n%%EOF".getBytes()).mediaType()).isEqualTo("application/pdf");
        assertThat(read("a.docx", zip("[Content_Types].xml", "word/document.xml")).mediaType())
                .endsWith("wordprocessingml.document");
    }

    @Test
    void rejectsEmptyOversizedAndUnsafeNames() {
        reject("x.txt", new byte[0], 400);
        reject("x.txt", new byte[10485761], 413);
        reject("../x.txt", new byte[1], 400);
        reject("C:\\x.txt", new byte[1], 400);
        reject("x\r\n.txt", new byte[1], 400);
    }

    @Test
    void rejectsSpoofedAndMacroFiles() throws IOException {
        reject("a.pdf", "plain text".getBytes(), 415);
        reject("a.txt", new byte[] {0, 1}, 415);
        reject("a.txt", new byte[] {(byte) 0xff}, 415);
        reject("a.exe", "test".getBytes(), 415);
        reject("a.docx", zip("word/document.xml"), 415);
        reject("a.docx", zip("[Content_Types].xml", "word/document.xml", "word/vbaProject.bin"), 415);
    }

    private void reject(String name, byte[] bytes, int status) {
        assertThatThrownBy(() -> read(name, bytes)).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode().value()).isEqualTo(status));
    }
}
