package nl.logius.ebms.orchestrator.controller;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.orchestrator.dto.PayloadUploadResponse;
import nl.logius.ebms.orchestrator.mime.AttachmentNames;
import nl.logius.ebms.orchestrator.payload.PayloadContent;
import nl.logius.ebms.orchestrator.payload.PayloadStore;
import nl.logius.ebms.orchestrator.payload.StoredPayload;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.UUID;

/**
 * Upload en download van bijlagen (binair, zonder base64) via de payload-store van de orchestrator.
 * De backoffice neemt het antwoord over in {@code attachments[]} van het uitgaande AMQP-bericht,
 * zodat het bestand niet via de queue hoeft en geen gedeeld volume nodig is.
 */
@RestController
@RequestMapping("/api/payloads")
@RequiredArgsConstructor
public class PayloadController {

    private static final String UPLOAD_FOLDER = "upload";

    private final PayloadStore payloadStore;

    @Value("${ebms.payload.max-bytes:26214400}")
    private long maxBytes = 26_214_400L;

    @PostMapping
    public ResponseEntity<PayloadUploadResponse> upload(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > maxBytes) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Payload is groter dan " + maxBytes + " bytes");
        }
        String contentType = request.getHeader(HttpHeaders.CONTENT_TYPE);
        if (contentType == null || contentType.isBlank()) {
            contentType = "application/octet-stream";
        }

        StoredPayload stored;
        try {
            stored = payloadStore.store(UPLOAD_FOLDER, UUID.randomUUID().toString(), request.getInputStream());
        } catch (EbmsException e) {
            HttpStatus status = "PAYLOAD_TOO_LARGE".equals(e.getErrorCode())
                ? HttpStatus.PAYLOAD_TOO_LARGE : HttpStatus.SERVICE_UNAVAILABLE;
            throw new ResponseStatusException(status, e.getMessage(), e);
        }
        if (stored.size() == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Lege payload");
        }
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(new PayloadUploadResponse(stored.ref(), contentType, stored.size(), stored.sha256(),
                AttachmentNames.sanitize(request.getHeader("X-Filename"))));
    }

    /**
     * Streamt een opgeslagen payload (bijv. een ontvangen bijlage) terug als binair bestand. De {@code ref}
     * komt uit {@code attachments[]} van het inkomende AMQP-bericht; type en SHA-256 staan daar ook.
     */
    @GetMapping
    public ResponseEntity<InputStreamResource> download(@RequestParam String ref) {
        PayloadContent content;
        try {
            content = payloadStore.open(ref);
        } catch (EbmsException e) {
            HttpStatus status = "PAYLOAD_TOO_LARGE".equals(e.getErrorCode())
                ? HttpStatus.PAYLOAD_TOO_LARGE : HttpStatus.NOT_FOUND;
            throw new ResponseStatusException(status, e.getMessage(), e);
        }
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .contentLength(content.size())
            .body(new InputStreamResource(content.stream()));
    }
}
