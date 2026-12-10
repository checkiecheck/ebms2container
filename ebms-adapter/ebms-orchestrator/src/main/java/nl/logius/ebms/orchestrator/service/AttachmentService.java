package nl.logius.ebms.orchestrator.service;

import lombok.RequiredArgsConstructor;
import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.common.model.amqp.PayloadAttachment;
import nl.logius.ebms.orchestrator.entity.EbmsAttachmentEntity;
import nl.logius.ebms.orchestrator.mime.AttachmentNames;
import nl.logius.ebms.orchestrator.mime.MimePart;
import nl.logius.ebms.orchestrator.mime.MultipartRelated;
import nl.logius.ebms.orchestrator.payload.PayloadStore;
import nl.logius.ebms.orchestrator.repository.EbmsAttachmentRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Laden, opslaan en registreren van bijlagen (ebMS2 payload containers).
 */
@Service
@RequiredArgsConstructor
public class AttachmentService {

    /** Een te verzenden bijlage: metadata (met toegewezen Content-ID) plus de MIME-inhoud. */
    public record Loaded(PayloadAttachment metadata, MimePart part) {
    }

    private final PayloadStore payloadStore;
    private final EbmsAttachmentRepository repository;

    @Value("${ebms.payload.max-bytes:26214400}")
    private long maxBytes = 26_214_400L;

    /** Leest de bytes uit de payload-store en controleert grootte en (optioneel) de SHA-256. */
    public List<Loaded> loadForSend(List<PayloadAttachment> declared) {
        List<Loaded> loaded = new ArrayList<>();
        Set<String> contentIds = new HashSet<>();
        long total = 0;
        for (PayloadAttachment attachment : declared) {
            byte[] bytes = payloadStore.read(attachment.getRef());
            total += bytes.length;
            if (total > maxBytes) {
                throw new EbmsException("PAYLOAD_TOO_LARGE",
                    "Bijlagen zijn samen groter dan " + maxBytes + " bytes");
            }
            String sha256 = sha256(bytes);
            if (attachment.getSha256() != null && !attachment.getSha256().equalsIgnoreCase(sha256)) {
                throw new EbmsException("PAYLOAD_INTEGRITY",
                    "SHA-256 van " + attachment.getRef() + " komt niet overeen met de opgegeven waarde");
            }
            if (attachment.getSize() != null && attachment.getSize() != bytes.length) {
                throw new EbmsException("PAYLOAD_INTEGRITY",
                    "Grootte van " + attachment.getRef() + " komt niet overeen met de opgegeven waarde");
            }
            String contentId = attachment.getContentId() == null || attachment.getContentId().isBlank()
                ? UUID.randomUUID() + "@ebms-orchestrator"
                : MultipartRelated.stripBrackets(attachment.getContentId());
            if (!contentIds.add(contentId)) {
                throw new EbmsException("INVALID_ATTACHMENT", "Dubbele Content-ID: " + contentId);
            }
            String contentType = attachment.getContentType() == null || attachment.getContentType().isBlank()
                ? "application/octet-stream" : attachment.getContentType();
            String fileName = AttachmentNames.sanitize(attachment.getFileName());
            if (fileName == null) {
                fileName = AttachmentNames.fromXmlPayload(contentType, bytes);
            }
            loaded.add(new Loaded(
                PayloadAttachment.builder().contentId(contentId).contentType(contentType)
                    .ref(attachment.getRef()).size((long) bytes.length).sha256(sha256).fileName(fileName).build(),
                new MimePart(contentId, contentType, bytes, fileName)));
        }
        return loaded;
    }

    /** Slaat ontvangen bijlagen op in de payload-store en registreert ze bij het bericht. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<PayloadAttachment> storeInbound(String messageId, List<MimePart> parts) {
        long total = 0;
        List<PayloadAttachment> stored = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            MimePart part = parts.get(i);
            total += part.content().length;
            if (total > maxBytes) {
                throw new EbmsException("MimeProblem",
                    "Bijlagen zijn samen groter dan " + maxBytes + " bytes");
            }
            String sha256 = sha256(part.content());
            String ref = payloadStore.write("inbound/" + messageId, i + "-" + sha256.substring(0, 12), part.content());
            String fileName = part.fileName() != null
                ? part.fileName() : AttachmentNames.fromXmlPayload(part.contentType(), part.content());
            stored.add(PayloadAttachment.builder().contentId(part.contentId()).contentType(part.contentType())
                .ref(ref).size((long) part.content().length).sha256(sha256).fileName(fileName).build());
        }
        persist(messageId, stored);
        return stored;
    }

    /** Vervangt de geregistreerde bijlagen van een bericht (idempotent, ook bij herverzenden). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void replaceAll(String messageId, List<PayloadAttachment> attachments) {
        persist(messageId, attachments);
    }

    @Transactional(readOnly = true)
    public List<PayloadAttachment> find(String messageId) {
        return repository.findByMessageIdOrderByPartIndex(messageId).stream()
            .map(entity -> PayloadAttachment.builder().contentId(entity.getContentId())
                .contentType(entity.getContentType()).ref(entity.getRef())
                .size(entity.getSizeBytes()).sha256(entity.getSha256()).fileName(entity.getFileName()).build())
            .toList();
    }

    /** Bijlagen van meerdere berichten in één query (voor de berichtenlijst); berichten zonder bijlagen ontbreken. */
    @Transactional(readOnly = true)
    public Map<String, List<PayloadAttachment>> findForMessages(Collection<String> messageIds) {
        if (messageIds.isEmpty()) {
            return Map.of();
        }
        Map<String, List<PayloadAttachment>> byMessage = new LinkedHashMap<>();
        for (EbmsAttachmentEntity entity : repository.findByMessageIdInOrderByMessageIdAscPartIndexAsc(messageIds)) {
            byMessage.computeIfAbsent(entity.getMessageId(), id -> new ArrayList<>())
                .add(PayloadAttachment.builder().contentId(entity.getContentId())
                    .contentType(entity.getContentType()).ref(entity.getRef())
                    .size(entity.getSizeBytes()).sha256(entity.getSha256()).fileName(entity.getFileName()).build());
        }
        return byMessage;
    }

    private void persist(String messageId, List<PayloadAttachment> attachments) {
        repository.deleteByMessageId(messageId);
        repository.flush();
        List<EbmsAttachmentEntity> rows = new ArrayList<>();
        for (int i = 0; i < attachments.size(); i++) {
            PayloadAttachment a = attachments.get(i);
            rows.add(EbmsAttachmentEntity.builder().messageId(messageId).partIndex(i)
                .contentId(a.getContentId()).contentType(a.getContentType()).sizeBytes(a.getSize())
                .sha256(a.getSha256()).ref(a.getRef()).fileName(a.getFileName()).build());
        }
        repository.saveAll(rows);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
