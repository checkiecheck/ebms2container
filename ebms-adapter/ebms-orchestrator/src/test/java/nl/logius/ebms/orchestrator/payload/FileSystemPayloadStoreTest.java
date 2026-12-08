package nl.logius.ebms.orchestrator.payload;

import nl.logius.ebms.common.exception.EbmsException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileSystemPayloadStoreTest {

    @TempDir
    Path root;

    @Test
    void writeThenRead_roundTrips() {
        FileSystemPayloadStore store = new FileSystemPayloadStore(root.toString(), 1024);

        String ref = store.write("inbound/msg-1", "0-abc", new byte[] {1, 2, 3});

        assertThat(ref).isEqualTo("inbound_msg-1/0-abc");
        assertThat(store.read(ref)).containsExactly(1, 2, 3);
        assertThat(store.read("file:" + ref)).containsExactly(1, 2, 3);
    }

    @Test
    void read_rejectsPathsOutsideTheStore() throws Exception {
        Path outside = Files.createTempFile("secret", ".bin");
        FileSystemPayloadStore store = new FileSystemPayloadStore(root.toString(), 1024);

        assertCode(() -> store.read("../" + outside.getFileName()), "PAYLOAD_NOT_FOUND");
        assertCode(() -> store.read(outside.toString()), "PAYLOAD_NOT_FOUND");
        assertCode(() -> store.read(""), "PAYLOAD_NOT_FOUND");
        assertCode(() -> store.read("."), "PAYLOAD_NOT_FOUND");
    }

    @Test
    void read_rejectsSymlinkThatEscapesTheStore() throws Exception {
        Path outside = Files.createTempFile("secret", ".bin");
        Files.createSymbolicLink(root.resolve("link.bin"), outside);
        FileSystemPayloadStore store = new FileSystemPayloadStore(root.toString(), 1024);

        assertCode(() -> store.read("link.bin"), "PAYLOAD_NOT_FOUND");
    }

    @Test
    void missingAndOversizedPayloads_areReported() {
        FileSystemPayloadStore store = new FileSystemPayloadStore(root.toString(), 4);

        assertCode(() -> store.read("nope.bin"), "PAYLOAD_NOT_FOUND");
        assertCode(() -> store.write("f", "n", new byte[5]), "PAYLOAD_TOO_LARGE");

        FileSystemPayloadStore big = new FileSystemPayloadStore(root.toString(), 10);
        String ref = big.write("f", "n", new byte[8]);
        assertCode(() -> new FileSystemPayloadStore(root.toString(), 4).read(ref), "PAYLOAD_TOO_LARGE");
    }

    @Test
    void write_sanitizesNames() {
        FileSystemPayloadStore store = new FileSystemPayloadStore(root.toString(), 1024);

        String ref = store.write("../evil", "a/b", new byte[1]);

        assertThat(ref).matches("[^/]+/[^/]+").doesNotStartWith("/");
        assertThat(store.read(ref)).hasSize(1);
    }

    @Test
    void store_streamsAndReportsSizeAndSha256() throws Exception {
        FileSystemPayloadStore store = new FileSystemPayloadStore(root.toString(), 1024);

        StoredPayload stored = store.store("upload", "abc", new java.io.ByteArrayInputStream("hello".getBytes()));

        assertThat(stored.ref()).isEqualTo("upload/abc");
        assertThat(stored.size()).isEqualTo(5);
        assertThat(stored.sha256()).isEqualTo("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824");
        assertThat(store.read(stored.ref())).isEqualTo("hello".getBytes());
    }

    @Test
    void store_abortsOversizedStreamWithoutLeavingFiles() throws Exception {
        FileSystemPayloadStore store = new FileSystemPayloadStore(root.toString(), 4);

        assertCode(() -> store.store("upload", "big", new java.io.ByteArrayInputStream(new byte[10])),
            "PAYLOAD_TOO_LARGE");

        try (var files = Files.walk(root)) {
            assertThat(files.filter(Files::isRegularFile)).isEmpty();
        }
    }

    private void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo(code));
    }
}
