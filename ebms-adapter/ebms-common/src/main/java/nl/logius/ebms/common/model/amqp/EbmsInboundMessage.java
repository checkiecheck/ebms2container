package nl.logius.ebms.common.model.amqp;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.*;
import nl.logius.ebms.common.model.ebxml.EbxmlMessageHeader;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * AMQP-bericht voor binnenkomende ebMS2-berichten.
 * Gepubliceerd door {@code ebms-orchestrator} op de queue van de CPA-service
 * ({@code ebms.inbound.svc.<service>}) na succesvolle SOAP-ontvangst en state-persistentie.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class EbmsInboundMessage {

    /** Intern database-ID van het bericht. */
    private String messageId;

    /** ebXML ConversationId voor correlatie. */
    private String conversationId;

    /** Queue waarop dit bericht is gepubliceerd. */
    private String targetQueue;

    /** Volledig geparsed MessageHeader object. */
    private EbxmlMessageHeader header;

    /** Verwijzing naar payload-opslag (bijv. S3-sleutel of bestandspad). */
    private String payloadRef;

    /** MIME-type van de payload (bijv. {@code application/xml}). */
    private String payloadContentType;

    /** Ontvangen bijlagen; bytes staan in de payload-store (zie {@code ref}). */
    @Builder.Default
    private List<PayloadAttachment> attachments = new ArrayList<>();

    /** Ruw SOAP-bericht (alleen voor debugging; weglaten in productie). */
    private String rawSoapXml;

    private Instant receivedAt;

    /** True als de handtekening succesvol geverifieerd is door crypto-service. */
    @Builder.Default
    private boolean signatureVerified = false;

    /** True als het bericht versleuteld was (XML-Enc). */
    @Builder.Default
    private boolean encryptionApplied = false;
}
