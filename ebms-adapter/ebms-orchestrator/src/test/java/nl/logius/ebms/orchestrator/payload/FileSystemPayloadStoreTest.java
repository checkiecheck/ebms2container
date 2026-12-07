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

    private void assertCode(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo(code));
    }
}
