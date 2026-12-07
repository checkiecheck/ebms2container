package nl.logius.ebms.orchestrator.payload;

import lombok.extern.slf4j.Slf4j;
import nl.logius.ebms.common.exception.EbmsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * Payload-store op het bestandssysteem (bijvoorbeeld een gemount volume). Verwijzingen zijn
 * relatief aan de store-root; paden die daaruit ontsnappen worden geweigerd.
 */
@Component
@Slf4j
public class FileSystemPayloadStore implements PayloadStore {

    private final Path root;
    private final long maxBytes;

    public FileSystemPayloadStore(
            @Value("${ebms.payload.store-path:${java.io.tmpdir}/ebms-payloads}") String storePath,
            @Value("${ebms.payload.max-bytes:26214400}") long maxBytes) {
        this.root = Paths.get(storePath).toAbsolutePath().normalize();
        this.maxBytes = maxBytes;
    }

    @Override
    public byte[] read(String ref) {
        Path path = resolve(ref);
        try {
            if (!Files.isRegularFile(path)) {
                throw new EbmsException("PAYLOAD_NOT_FOUND", "Payload niet gevonden: " + ref);
            }
            if (!path.toRealPath().startsWith(root.toRealPath())) {
                throw new EbmsException("PAYLOAD_NOT_FOUND", "Payload ligt buiten de store: " + ref);
            }
            if (Files.size(path) > maxBytes) {
                throw new EbmsException("PAYLOAD_TOO_LARGE",
                    "Payload " + ref + " is groter dan " + maxBytes + " bytes");
            }
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new EbmsException("PAYLOAD_NOT_FOUND", "Payload niet leesbaar: " + ref, e);
        }
    }

    @Override
    public String write(String folder, String name, byte[] content) {
        if (content.length > maxBytes) {
            throw new EbmsException("PAYLOAD_TOO_LARGE",
                "Payload is groter dan " + maxBytes + " bytes (" + content.length + ")");
        }
        String ref = sanitize(folder) + "/" + sanitize(name);
        Path target = resolve(ref);
        try {
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), ".tmp-" + UUID.randomUUID(), ".part");
            try {
                Files.write(temp, content);
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new EbmsException("TEMPORARY_FAILURE", "Payload kon niet worden opgeslagen: " + e.getMessage(), e);
        }
        return ref;
    }

    private Path resolve(String ref) {
        if (ref == null || ref.isBlank()) {
            throw new EbmsException("PAYLOAD_NOT_FOUND", "Lege payload-verwijzing");
        }
        String relative = ref.startsWith("file:") ? ref.substring(5) : ref;
        Path path = root.resolve(relative).normalize();
        if (!path.startsWith(root) || path.equals(root)) {
            throw new EbmsException("PAYLOAD_NOT_FOUND", "Ongeldige payload-verwijzing: " + ref);
        }
        return path;
    }

    private static String sanitize(String value) {
        String clean = value.replaceAll("[^A-Za-z0-9._-]", "_");
        if (clean.isBlank() || clean.equals(".") || clean.equals("..")) {
            return "_" + clean.length();
        }
        return clean.length() > 120 ? clean.substring(0, 120) : clean;
    }
}
