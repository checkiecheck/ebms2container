package nl.logius.ebms.orchestrator.payload;

import lombok.extern.slf4j.Slf4j;
import nl.logius.ebms.common.exception.EbmsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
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
        Path path = locate(ref);
        try {
            return Files.readAllBytes(path);
        } catch (IOException e) {
            throw new EbmsException("PAYLOAD_NOT_FOUND", "Payload niet leesbaar: " + ref, e);
        }
    }

    @Override
    public PayloadContent open(String ref) {
        Path path = locate(ref);
        try {
            return new PayloadContent(Files.newInputStream(path), Files.size(path));
        } catch (IOException e) {
            throw new EbmsException("PAYLOAD_NOT_FOUND", "Payload niet leesbaar: " + ref, e);
        }
    }

    /** Valideert de verwijzing (binnen de store, bestaand, niet te groot) en geeft het bestandspad. */
    private Path locate(String ref) {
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
            return path;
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
        return store(folder, name, new ByteArrayInputStream(content)).ref();
    }

    @Override
    public StoredPayload store(String folder, String name, InputStream content) {
        String ref = sanitize(folder) + "/" + sanitize(name);
        Path target = resolve(ref);
        MessageDigest digest = newDigest();
        long size = 0;
        try {
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), ".tmp-" + UUID.randomUUID(), ".part");
            try (OutputStream out = Files.newOutputStream(temp)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = content.read(buffer)) != -1) {
                    size += read;
                    if (size > maxBytes) {
                        throw new EbmsException("PAYLOAD_TOO_LARGE", "Payload is groter dan " + maxBytes + " bytes");
                    }
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                }
                out.close();
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new EbmsException("TEMPORARY_FAILURE", "Payload kon niet worden opgeslagen: " + e.getMessage(), e);
        }
        return new StoredPayload(ref, size, HexFormat.of().formatHex(digest.digest()));
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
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
