package nl.logius.ebms.orchestrator.service;

import jakarta.xml.soap.SOAPMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import nl.logius.ebms.common.exception.DuplicateMessageException;
import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.common.model.amqp.AuditEvent;
import nl.logius.ebms.common.model.amqp.EbmsInboundMessage;
import nl.logius.ebms.common.model.amqp.EbmsAckEvent;
import nl.logius.ebms.common.model.amqp.EbmsOutboundMessage;
import nl.logius.ebms.common.model.amqp.PayloadAttachment;
import nl.logius.ebms.common.model.cpa.DeliveryChannelDto;
import nl.logius.ebms.common.model.cpa.PartnerCertificateDto;
import nl.logius.ebms.common.model.ebxml.AckRequested;
import nl.logius.ebms.common.model.ebxml.EbxmlMessageHeader;
import nl.logius.ebms.common.model.ebxml.EbxmlProfile;
import nl.logius.ebms.common.model.ebxml.MessageInfo;
import nl.logius.ebms.common.model.ebxml.PartyId;
import nl.logius.ebms.common.model.ebxml.ServiceType;
import nl.logius.ebms.orchestrator.config.RabbitMqConfig;
import nl.logius.ebms.orchestrator.config.RetryProperties;
import nl.logius.ebms.orchestrator.entity.EbmsMessageEntity;
import nl.logius.ebms.orchestrator.entity.MessageDirection;
import nl.logius.ebms.orchestrator.entity.MessageStatus;
import nl.logius.ebms.orchestrator.mime.MimePart;
import nl.logius.ebms.orchestrator.repository.EbmsMessageRepository;
import nl.logius.ebms.orchestrator.soap.SoapHelper;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Kernservice van de ebms-orchestrator.
 *
 * <p>Verantwoordelijkheden:
 * <ol>
 *   <li>Valideer het inkomende bericht (duplicate check, OIN-validatie)</li>
 *   <li>Persisteer bericht-state in PostgreSQL</li>
 *   <li>Publiceer op RabbitMQ (inbound queue)</li>
 *   <li>Retourneer ACK-SOAP-bericht</li>
 *   <li>Scheduled: opschonen verlopen berichten en Reliable Messaging retries</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OrchestratorService {

    private final EbmsMessageRepository messageRepository;
    private final RabbitTemplate        rabbitTemplate;
    private final SoapHelper            soapHelper;
    private final CpaValidationService  cpaValidationService;
    private final CpaChannelCacheService cpaChannelCacheService;
    private final CryptoServiceClient   cryptoServiceClient;
    private final RetryProperties       retryProperties;
    private final InboundMessageTrackingService trackingService;
    private final OutboundMessageTrackingService outboundTrackingService;
    private final AckSendingService     ackSendingService;
    private final InboundRoutingService inboundRoutingService;
    private final AttachmentService     attachmentService;

    @Value("${ebms.inbound.decryption-key-alias:encryption-key}")
    private String decryptionKeyAlias;

    @Value("${ebms.security.enforce-inbound-oin-validation:true}")
    private boolean enforceInboundOinValidation;

    @Value("${ebms.outbound.signing-key-alias:signing-key}")
    private String signingKeyAlias;

    // ── Inbound message processing ────────────────────────────────────────

    /**
     * Verwerkt een binnenkomend ebMS2-bericht.
     *
     * @param request       het originele SOAP-bericht
     * @param header        het geparsede ebXML MessageHeader object
     * @param rawSoap       het volledige SOAP-bericht als string (voor audit)
     * @param clientOin     het OIN uit de X-Forwarded-Client-OIN mTLS-header
     * @return              SOAP ACK-bericht (of lege response bij Best Effort)
     */
    public SOAPMessage processInboundMessage(SOAPMessage request,
                                              EbxmlMessageHeader header,
                                              String rawSoap,
                                              String clientOin) {
        return processInboundMessage(request, header, rawSoap, clientOin, List.of());
    }

    /**
     * Als {@link #processInboundMessage(SOAPMessage, EbxmlMessageHeader, String, String)}, voor een
     * multipart-bericht: {@code attachments} zijn de MIME-delen naast de SOAP-envelop.
     */
    public SOAPMessage processInboundMessage(SOAPMessage request,
                                              EbxmlMessageHeader header,
                                              String rawSoap,
                                              String clientOin,
                                              List<MimePart> attachments) {
        String messageId     = header.getMessageInfo().getMessageId();
        String conversationId = header.getConversationId();
        String cpaId         = header.getCpaId();

        log.info("[INBOUND] messageId={} cpaId={} from={} action={}",
            messageId, cpaId,
            header.getFrom().isEmpty() ? "?" : header.getFrom().get(0).getValue(),
            header.getAction());

        try {
            // 0. Anti-spoofing: gateway-geverifieerd OIN (X-Forwarded-Client-OIN) moet overeenkomen
            //    met het door de partij zelf opgegeven eb:From/PartyId (voorkomt identiteitspoofing).
            validateInboundOin(header, clientOin, messageId);

            // 1. CPA-validatie via cpa-service (fail-closed)
            CpaValidationResult cpaResult = cpaValidationService.validateCpaAndOin(cpaId, clientOin);
            if (!cpaResult.isValid()) {
                log.warn("[CPA-BLOCKED] messageId={} reden={}", messageId, cpaResult.getErrorMessage());
                String code = cpaResult.isServiceUnavailable()
                    ? "TEMPORARY_FAILURE" : "CPA_VALIDATION_FAILED";
                throw new EbmsException(code, cpaResult.getErrorMessage());
            }

            // 1b. Ontvanger is eigen organisatie en service/action zijn een CanReceive-route in de CPA
            inboundRoutingService.validate(header, soapHelper.hasSignature(request));

            // 1c. Manifest en MIME-delen moeten exact overeenkomen (alleen voor business-berichten)
            if (!InboundRoutingService.isEbmsSystemMessage(header)) {
                validateAttachments(request, attachments);
            }

            // 2. Inbound decryptie (Digikoppeling osb-*-e profielen: decrypt dan verify)
            String processedSoap = rawSoap;
            if (soapHelper.hasEncryptedBody(request)) {
                log.info("[INBOUND] Versleuteld bericht ontvangen – ontsleutelen: messageId={}", messageId);
                processedSoap = cryptoServiceClient.decrypt(rawSoap, decryptionKeyAlias, messageId);
                log.info("[INBOUND] Ontsleuteling geslaagd: messageId={}", messageId);
            }

            // 3. Inbound handtekeningverificatie (Digikoppeling osb-*-s profielen)
            if (soapHelper.hasSignature(request)) {
                log.info("[INBOUND] Ondertekend bericht – verificatie: messageId={}", messageId);
                String fromPartyId = header.getFrom().isEmpty()
                    ? null : header.getFrom().get(0).getValue();
                if (fromPartyId == null || fromPartyId.isBlank()) {
                    throw new EbmsException("SecurityFailure",
                        "Signature verification failed: sender PartyId is missing");
                }
                List<PartnerCertificateDto> signingCertificates = cpaValidationService
                    .getPartnerCertificates(cpaId, fromPartyId).stream()
                    .filter(this::isSigningCertificate)
                    .toList();
                if (signingCertificates.isEmpty()) {
                    throw new EbmsException("SecurityFailure",
                        "Signature verification failed: no CPA registered signing certificate for sender");
                }
                cryptoServiceClient.verifyAgainstCertificates(
                    processedSoap, messageId, signingCertificates);
                log.info("[INBOUND] Handtekening geverifieerd: messageId={}", messageId);
            }

            // 4. Claim vóór publicatie: duplicate-elimination is statusbewust en atomair.
            InboundMessageTrackingService.ClaimResult claim = trackingService
                .claimForProcessing(header, processedSoap, clientOin);
            if (claim.status() == InboundMessageTrackingService.ClaimStatus.DUPLICATE) {
                log.warn("[DUPLICATE] messageId={}", messageId);
                persistDuplicate(messageId, header);
                throw new DuplicateMessageException(messageId);
            }
            if (claim.status() == InboundMessageTrackingService.ClaimStatus.IN_PROGRESS) {
                throw new EbmsException("TEMPORARY_IN_PROGRESS",
                    "Message is currently being processed");
            }
            if (claim.status() == InboundMessageTrackingService.ClaimStatus.PERMANENT_FAILURE) {
                throw new EbmsException(claim.errorCode(), claim.errorMessage());
            }

            // 6. Business-berichten: publiceer op de queue van de CPA-service (met broker-confirm).
            //    ebMS-systeemberichten (Pong, MessageError) gaan nooit naar een BO-queue.
            boolean systemMessage = InboundRoutingService.isEbmsSystemMessage(header);
            String targetQueue = null;
            if (!systemMessage) {
                List<PayloadAttachment> storedAttachments = attachments.isEmpty()
                    ? List.of() : attachmentService.storeInbound(messageId, attachments);
                EbmsInboundMessage amqpMsg = EbmsInboundMessage.builder()
                    .messageId(messageId)
                    .conversationId(conversationId)
                    .header(header)
                    .rawSoapXml(processedSoap)
                    .attachments(new ArrayList<>(storedAttachments))
                    .receivedAt(Instant.now())
                    .build();
                targetQueue = inboundRoutingService.publish(amqpMsg);
            }

            // 7. Publiceer audit-event
            publishAudit(AuditEvent.builder()
                .eventType("MESSAGE_RECEIVED")
                .messageId(messageId)
                .conversationId(conversationId)
                .cpaId(cpaId)
                .partyId(clientOin)
                .action(header.getAction())
                .result("SUCCESS")
                .build());

            // 8. Terminale status bijwerken: businessberichten zijn afgeleverd, ebMS-
            // systeemsignalen zijn door de orchestrator zelf verwerkt.
            if (isMessageError(header)) {
                markReferencedOutboundFailed(header, request);
                trackingService.markProcessed(messageId);
            } else if (systemMessage) {
                trackingService.markProcessed(messageId);
            } else {
                trackingService.markDelivered(messageId, targetQueue);
            }

            // 9. Construeer en retourneer respons: synchrone ACK, of een lege respons + een
            //    losse asynchrone ACK op de achtergrond (CPA syncReplyMode="none" - Digikoppeling-
            //    default conform Koppelvlakstandaard ebMS2 v3.3+).
            String fromPartyId = header.getFrom().isEmpty() ? null : header.getFrom().get(0).getValue();
            return buildInboundResponse(header, cpaId, fromPartyId);

        } catch (DuplicateMessageException e) {
            // Al afgehandeld door persistDuplicate() (audit + duplicate_count gepubliceerd) -
            // origineel bericht blijft ongewijzigd. Spec-conform (ebXML MSG v2.0 §7.4 Duplicate
            // Elimination): het eerder gegenereerde antwoord opnieuw sturen i.p.v. een foutmelding,
            // zodat een verzender die zijn RM-retry deed omdat het eerste antwoord verloren ging,
            // nu alsnog een geldige ACK/bevestiging krijgt (en bij async-mode een nieuwe
            // ACK-verzendpoging op de achtergrond triggert).
            String fromPartyId = header.getFrom().isEmpty() ? null : header.getFrom().get(0).getValue();
            return buildInboundResponse(header, cpaId, fromPartyId);
        } catch (EbmsException e) {
            log.error("[INBOUND] Afgewezen: messageId={} code={} reden={}",
                messageId, e.getErrorCode(), e.getMessage());
            if ("TEMPORARY_FAILURE".equals(e.getErrorCode())) {
                trackingService.markRetryableFailure(header, rawSoap, clientOin, e.getMessage());
            } else if ("TEMPORARY_IN_PROGRESS".equals(e.getErrorCode())) {
                // Een andere consumer bezit de claim; laat zijn PROCESSING-status intact.
            } else {
                trackingService.persistFailed(header, rawSoap, clientOin,
                    "[" + e.getErrorCode() + "] " + e.getMessage());
            }
            publishAudit(AuditEvent.builder()
                .eventType("MESSAGE_REJECTED")
                .messageId(messageId)
                .cpaId(cpaId)
                .partyId(clientOin)
                .result("FAILURE")
                .errorDetail(e.getMessage())
                .build());
            throw e;
        } catch (Exception e) {
            log.error("[INBOUND] Onverwachte fout: messageId={}", messageId, e);
            trackingService.persistFailed(header, rawSoap, clientOin,
                e.getClass().getSimpleName() + ": " + (e.getMessage() != null ? e.getMessage() : "<geen detail>"));
            publishAudit(AuditEvent.builder()
                .eventType("MESSAGE_REJECTED")
                .messageId(messageId)
                .cpaId(cpaId)
                .partyId(clientOin)
                .result("FAILURE")
                .errorDetail(e.getMessage())
                .build());
            throw e;
        }
    }

    // ── Reliable Messaging: sync/async respons ────────────────────────────

    /**
     * Controleert dat de {@code cid:}-verwijzingen in het manifest en de MIME-delen één-op-één
     * overeenkomen. Bijlagen bij ondertekende of versleutelde berichten worden geweigerd zolang de
     * handtekening/versleuteling de bijlage niet kan dekken.
     */
    private void validateAttachments(SOAPMessage request, List<MimePart> attachments) {
        List<String> referenced = soapHelper.parseManifestContentIds(request);
        if (referenced.isEmpty() && attachments.isEmpty()) {
            return;
        }
        Set<String> parts = new HashSet<>();
        for (MimePart part : attachments) {
            if (!parts.add(part.contentId())) {
                throw new EbmsException("MimeProblem", "Dubbele Content-ID: " + part.contentId());
            }
        }
        Set<String> references = new HashSet<>(referenced);
        for (String contentId : references) {
            if (!parts.contains(contentId)) {
                throw new EbmsException("MimeProblem",
                    "Manifest verwijst naar een niet-bestaand MIME-deel: cid:" + contentId);
            }
        }
        for (String contentId : parts) {
            if (!references.contains(contentId)) {
                throw new EbmsException("MimeProblem",
                    "MIME-deel zonder verwijzing in het manifest: " + contentId);
            }
        }
        if (soapHelper.hasSignature(request) || soapHelper.hasEncryptedBody(request)) {
            throw new EbmsException("NotSupported",
                "Bijlagen bij ondertekende of versleutelde berichten worden nog niet ondersteund");
        }
    }

    // ── Reliable Messaging: sync/async respons ────────────────────────────

    /**
     * Bouwt de respons op een inkomend bericht: een synchrone ACK (in de HTTP-respons zelf),
     * een asynchrone ACK (lege HTTP-respons + losse achtergrond-verzending), of een lege respons
     * (best effort, geen ACK vereist).
     */
    private SOAPMessage buildInboundResponse(EbxmlMessageHeader header, String cpaId, String fromPartyId) {
        boolean needsAck = header.getAckRequested() != null;
        if (needsAck && isAsyncReplyMode(cpaId, fromPartyId)) {
            triggerAsyncAck(header, cpaId, fromPartyId);
            return soapHelper.createEmptyResponse();
        }
        return needsAck
            ? createSynchronousAck(header, cpaRequiresSigning(cpaId, fromPartyId))
            : soapHelper.createEmptyResponse();
    }

    private SOAPMessage createSynchronousAck(EbxmlMessageHeader header, boolean cpaRequiresSigning) {
        SOAPMessage ack = soapHelper.createAck(header);
        AckRequested ackRequested = header.getAckRequested();
        if (ackRequested == null || (!ackRequested.isSigned() && !cpaRequiresSigning)) {
            return ack;
        }

        String messageId = header.getMessageInfo().getMessageId();
        String ackXml = soapHelper.soapToString(ack);
        String signedAckXml = cryptoServiceClient.sign(ackXml, signingKeyAlias, messageId);
        return soapHelper.soapFromString(signedAckXml);
    }

    private boolean cpaRequiresSigning(String cpaId, String fromPartyId) {
        if (fromPartyId == null) {
            return false;
        }
        try {
            DeliveryChannelDto channel = cpaValidationService.getDeliveryChannel(cpaId, fromPartyId);
            return channel != null && channel.getDkProfile() != null
                && EbxmlProfile.fromCode(channel.getDkProfile()).requiresSigning();
        } catch (Exception e) {
            log.debug("[INBOUND] Kon CPA-signingbeleid niet bepalen (cpaId={} fromPartyId={}): {}",
                cpaId, fromPartyId, e.getMessage());
            return false;
        }
    }

    /**
     * Start de async-ACK-verzending, geïsoleerd van het hoofdpad.
     *
     * <p>Op dit punt is het bericht zelf al succesvol ontvangen, gepersisteerd en op de
     * AMQP-queue gepubliceerd (stap 5-8). {@code @Async} submit't de taak synchroon aan de
     * {@code ackTaskExecutor}-queue - is die vol (bv. een piek aan async-ACK's), dan gooit de
     * executor direct een {@code TaskRejectedException} in DEZE thread, vóórdat de taak zelf ooit
     * start. Zonder deze try/catch belandt die exception in het generieke foutpad van
     * {@code processInboundMessage()}, wat het al succesvolle bericht ten onrechte op FAILED zou
     * zetten en een foutrespons naar de partner zou sturen.
     */
    private void triggerAsyncAck(EbxmlMessageHeader header, String cpaId, String fromPartyId) {
        try {
            ackSendingService.sendAsyncAck(header, cpaId, fromPartyId);
        } catch (Exception e) {
            log.error("[INBOUND] Kon async-ACK-taak niet inplannen (ackTaskExecutor mogelijk vol) - "
                + "het bericht zelf is al succesvol verwerkt; een RM-retry van de partner triggert "
                + "later een nieuwe ACK-poging: messageId={} reden={}",
                header.getMessageInfo().getMessageId(), e.getMessage());
        }
    }

    /**
     * True als de CPA voor deze afzender {@code syncReplyMode="none"} voorschrijft (Digikoppeling-
     * default). Fail-safe: bij een onbekend/onbereikbaar afleverkanaal blijft het huidige
     * synchrone gedrag behouden i.p.v. de verwerking te blokkeren.
     */
    private boolean isAsyncReplyMode(String cpaId, String fromPartyId) {
        try {
            DeliveryChannelDto channel = cpaValidationService.getDeliveryChannel(cpaId, fromPartyId);
            return "none".equalsIgnoreCase(channel.getSyncReplyMode());
        } catch (Exception e) {
            log.debug("[INBOUND] Kon syncReplyMode niet bepalen (cpaId={} fromPartyId={}) - "
                + "synchrone ACK blijft van kracht: {}", cpaId, fromPartyId, e.getMessage());
            return false;
        }
    }

    private boolean isMessageError(EbxmlMessageHeader header) {
        return header.getService() != null
            && SoapHelper.EBXML_PING_SERVICE.equals(header.getService().getValue())
            && "MessageError".equalsIgnoreCase(header.getAction());
    }

    private void markReferencedOutboundFailed(EbxmlMessageHeader header, SOAPMessage request) {
        String refToMessageId = header.getMessageInfo() != null
            ? header.getMessageInfo().getRefToMessageId() : null;
        if (refToMessageId == null || refToMessageId.isBlank()) {
            log.warn("[MESSAGE-ERROR] Geen RefToMessageId ontvangen voor messageId={}",
                header.getMessageInfo() != null ? header.getMessageInfo().getMessageId() : null);
            return;
        }

        SoapHelper.EbxmlError ebxmlError = soapHelper.parseErrorList(request);
        String errorCode = ebxmlError != null ? ebxmlError.errorCode() : "EBXML_ERROR";
        String description = ebxmlError != null ? ebxmlError.description() : "Async MessageError ontvangen";

        String senderPartyId = header.getFrom() != null && !header.getFrom().isEmpty()
            ? header.getFrom().get(0).getValue() : null;
        boolean fromOriginalRecipient = messageRepository
            .findByMessageIdAndDirection(refToMessageId, MessageDirection.OUTBOUND)
            .map(original -> isSignalFromOriginalRecipient(original, header.getCpaId(), senderPartyId))
            .orElse(false);
        if (!fromOriginalRecipient) {
            ignoreSignal("MessageError", refToMessageId, header.getCpaId(), header.getClientOin(),
                "afzender of CPA komt niet overeen met het oorspronkelijke uitgaande bericht");
            return;
        }

        outboundTrackingService.markFailed(refToMessageId,
            "[PARTNER_REJECTED] Async ebXML MessageError: [" + errorCode + "] " + description);
        log.warn("[MESSAGE-ERROR] Outbound bericht {} gemarkeerd als FAILED: [{}] {}",
            refToMessageId, errorCode, description);
    }

    /**
     * Een ACK of MessageError mag alleen een uitgaand bericht beïnvloeden als het komt van de
     * oorspronkelijke ontvanger, onder dezelfde CPA als waarmee het bericht is verzonden.
     */
    private boolean isSignalFromOriginalRecipient(EbmsMessageEntity original, String cpaId, String senderPartyId) {
        return cpaId != null && cpaId.equals(original.getCpaId())
            && senderPartyId != null && senderPartyId.equals(original.getToPartyId());
    }

    /**
     * Een afgewezen signaal wordt stil genegeerd (geen foutrespons aan de afzender, zodat een
     * aanvaller geen feedback krijgt); wel WARN-log en audit-event.
     */
    private void ignoreSignal(String signalType, String refToMessageId, String cpaId,
                              String clientOin, String reason) {
        log.warn("[SIGNAL-REJECTED] {} genegeerd: refToMessageId={} cpaId={} clientOin={} reden={}",
            signalType, refToMessageId, cpaId, clientOin, reason);
        publishAudit(AuditEvent.builder()
            .eventType("SIGNAL_REJECTED")
            .messageId(refToMessageId)
            .cpaId(cpaId)
            .partyId(clientOin)
            .result("FAILURE")
            .errorDetail(signalType + ": " + reason)
            .build());
    }

    // ── Scheduled taken ───────────────────────────────────────────────────

    /**
     * Verwerkt een inkomende ebMS2 {@code Acknowledgment} (ACK) die via HTTP binnenkomt.
     *
     * <p>Net als een regulier bericht doorloopt de ACK eerst de afzendervalidatie: mTLS-OIN gelijk
     * aan {@code eb:From} en een actieve CPA. Een ACK die daar niet doorheen komt, wordt genegeerd.
     * Daarna geldt {@link #applyAcknowledgment}.
     */
    @Transactional
    public SOAPMessage handleAcknowledgment(String refToMessageId, String rawSoap,
                                             String ackMessageId, boolean signaturePresent,
                                             String cpaId, String senderPartyId, String clientOin) {
        log.info("[ACK] Acknowledgment ontvangen voor messageId={}", refToMessageId);

        try {
            validateInboundOin(senderPartyId, clientOin, ackMessageId);
        } catch (EbmsException e) {
            ignoreSignal("ACK", refToMessageId, cpaId, clientOin, e.getMessage());
            return soapHelper.createEmptyResponse();
        }

        if (cpaId == null || cpaId.isBlank()) {
            ignoreSignal("ACK", refToMessageId, cpaId, clientOin, "CPAId ontbreekt in de ACK");
            return soapHelper.createEmptyResponse();
        }
        CpaValidationResult cpaResult = cpaValidationService.validateCpaAndOin(cpaId, clientOin);
        if (!cpaResult.isValid()) {
            if (cpaResult.isServiceUnavailable()) {
                throw new EbmsException("TEMPORARY_FAILURE", cpaResult.getErrorMessage());
            }
            ignoreSignal("ACK", refToMessageId, cpaId, clientOin, cpaResult.getErrorMessage());
            return soapHelper.createEmptyResponse();
        }

        return applyAcknowledgment(refToMessageId, rawSoap, ackMessageId, signaturePresent, cpaId, senderPartyId);
    }

    /**
     * Verwerkt een ACK die als synchrone HTTP-respons op ons uitgaande bericht terugkwam. Hier is
     * geen mTLS-OIN van een inkomende verbinding: de afzender is gezien via de server-TLS-verbinding
     * die wij zelf opbouwden. De koppeling aan het origineel en de handtekeningeis zijn dezelfde.
     */
    @Transactional
    public void handleSynchronousAcknowledgment(String refToMessageId, String rawSoap,
                                                String ackMessageId, boolean signaturePresent,
                                                String cpaId, String senderPartyId) {
        log.info("[ACK] Synchrone Acknowledgment ontvangen voor messageId={}", refToMessageId);
        applyAcknowledgment(refToMessageId, rawSoap, ackMessageId, signaturePresent, cpaId, senderPartyId);
    }

    /**
     * Zoekt het originele bericht via {@code RefToMessageId} op en zet de status van {@code SENT}
     * naar {@code DELIVERED}, mits de ACK van de oorspronkelijke ontvanger komt (zelfde CPA) en,
     * als de CPA ondertekening eist, ondertekend is.
     */
    private SOAPMessage applyAcknowledgment(String refToMessageId, String rawSoap,
                                            String ackMessageId, boolean signaturePresent,
                                            String cpaId, String senderPartyId) {
        if (refToMessageId == null || refToMessageId.isBlank()) {
            log.warn("[ACK] Geen RefToMessageId ontvangen");
            return soapHelper.createEmptyResponse();
        }

        messageRepository.findByMessageIdAndDirectionAndStatus(
                refToMessageId, MessageDirection.OUTBOUND, MessageStatus.SENT)
            .ifPresentOrElse(entity -> {
                if (!isSignalFromOriginalRecipient(entity, cpaId, senderPartyId)) {
                    ignoreSignal("ACK", refToMessageId, cpaId, null,
                        "afzender of CPA komt niet overeen met het oorspronkelijke uitgaande bericht");
                    return;
                }
                if (!signaturePresent && signatureRequiredFor(entity)) {
                    ignoreSignal("ACK", refToMessageId, cpaId, null,
                        "ongetekende ACK terwijl de CPA ondertekening eist (of dit niet vast te stellen was)");
                    return;
                }
                if (signaturePresent) {
                    String verificationMessageId = ackMessageId != null ? ackMessageId : refToMessageId;
                    String certificatePem = resolveAckCertificate(cpaId, senderPartyId);
                    cryptoServiceClient.verify(rawSoap, verificationMessageId, certificatePem);
                    log.info("[ACK] XML-DSig geverifieerd: refToMessageId={}", refToMessageId);
                }
                entity.setStatus(MessageStatus.DELIVERED);
                messageRepository.save(entity);
                log.info("[ACK] Bericht {} bijgewerkt naar DELIVERED", refToMessageId);

                // Audit-event
                publishAudit(AuditEvent.builder()
                    .eventType("MESSAGE_ACKNOWLEDGED")
                    .messageId(refToMessageId)
                    .conversationId(entity.getConversationId())
                    .cpaId(entity.getCpaId())
                    .result("SUCCESS")
                    .build());

                // Backoffice ACK-notificatie (ebms.ack.events)
                try {
                    rabbitTemplate.convertAndSend(
                        RabbitMqConfig.EXCHANGE_EBMS,
                        RabbitMqConfig.ROUTING_ACK,
                        EbmsAckEvent.builder()
                            .messageId(refToMessageId)
                            .conversationId(entity.getConversationId())
                            .cpaId(entity.getCpaId())
                            .ackSenderPartyId(entity.getToPartyId())
                            .acknowledgedAt(Instant.now())
                            .build());
                    log.info("[ACK] Backoffice-notificatie gepubliceerd: messageId={}", refToMessageId);
                } catch (Exception e) {
                    log.warn("[ACK] Backoffice-notificatie mislukt: {}", e.getMessage());
                }
            }, () -> {
                // Kan al DELIVERED zijn (dubbele ACK) of nooit verzonden zijn – log alleen
                log.warn("[ACK] Geen SENT-bericht gevonden voor refToMessageId={}", refToMessageId);
            });

        return soapHelper.createEmptyResponse();
    }

    /**
     * Bepaalt met dezelfde CPA-beslissing als bij verzenden ({@link CpaSignaturePolicy}) of de ACK
     * op dit bericht ondertekend moet zijn. Fail-closed: kan de route niet worden opgehaald, dan
     * telt een ongetekende ACK niet als aflevering.
     */
    private boolean signatureRequiredFor(EbmsMessageEntity original) {
        try {
            return CpaSignaturePolicy.requiresSignature(cpaChannelCacheService.getOutboundRoute(
                original.getCpaId(), original.getFromPartyId(), original.getToPartyId(),
                original.getService(), original.getServiceType(), original.getAction(),
                original.getFromRole(), original.getToRole()));
        } catch (Exception e) {
            log.warn("[ACK] CPA-route voor ondertekeningseis niet op te halen (fail-closed): messageId={} reden={}",
                original.getMessageId(), e.getMessage());
            return true;
        }
    }

    private String resolveAckCertificate(String cpaId, String fromPartyId) {
        if (cpaId == null || fromPartyId == null) {
            throw new EbmsException("CERTIFICATE_NOT_FOUND", "CPA of afzender ontbreekt voor ACK-verificatie");
        }
        List<PartnerCertificateDto> certificates = cpaValidationService.getPartnerCertificates(cpaId, fromPartyId);
        return certificates.stream()
            .filter(cert -> cert.getCertificateUsage() == null
                || cert.getCertificateUsage().toUpperCase().contains("SIGNING"))
            .filter(cert -> cert.getCertificatePem() != null && !cert.getCertificatePem().isBlank())
            .findFirst()
            .map(PartnerCertificateDto::getCertificatePem)
            .orElseThrow(() -> new EbmsException("CERTIFICATE_NOT_FOUND",
                "Geen bruikbaar partnercertificaat voor ACK-verificatie: CPA=" + cpaId
                    + " party=" + fromPartyId));
    }
    @Scheduled(fixedDelayString = "PT1H")
    @Transactional
    public void expireMessages() {
        List<EbmsMessageEntity> expired = messageRepository.findExpiredMessages(Instant.now());
        for (EbmsMessageEntity msg : expired) {
            msg.setStatus(MessageStatus.FAILED);
            log.warn("[EXPIRED] messageId={}", msg.getMessageId());
        }
        if (!expired.isEmpty()) {
            messageRepository.saveAll(expired);
            log.info("{}  berichten als FAILED gemarkeerd (TTL verstreken)", expired.size());
        }
    }

    /**
     * Reliable Messaging retry-scheduler.
     *
     * <p>Herneemt het verzenden van FAILED OUTBOUND berichten die nog retrypogingen over
     * hebben (INBOUND berichten worden hier bewust uitgesloten - zie
     * {@link EbmsMessageRepository#findMessagesForRetry}: een inbound-bericht heeft geen
     * zender-initieerbare "retry" op de orchestrator zelf).
     * Interval: configureerbaar via {@code ebms.reliable-messaging.retry-check-interval-ms}.
     */
    @Scheduled(fixedDelayString = "${ebms.reliable-messaging.retry-check-interval-ms:300000}")
    public void retryFailedMessages() {
        Instant retryBefore = Instant.now()
            .minusSeconds(retryProperties.getRetryIntervalSeconds());

        List<EbmsMessageEntity> candidates = messageRepository.findMessagesForRetry(
            retryProperties.getMaxRetries(), retryBefore);

        if (candidates.isEmpty()) {
            return;
        }

        log.info("[RETRY] {} kandidaat-bericht(en) gevonden voor herpoging", candidates.size());

        for (EbmsMessageEntity msg : candidates) {
            try {
                msg.setRetryCount((short) (msg.getRetryCount() + 1));
                msg.setLastRetryAt(Instant.now());
                msg.setStatus(MessageStatus.PROCESSING);
                messageRepository.save(msg);

                EbmsOutboundMessage retryMsg = EbmsOutboundMessage.builder()
                    .messageId(msg.getMessageId())
                    .header(buildRetryHeader(msg))
                    .payloadRef(msg.getPayloadRef())
                    .payloadContentType(msg.getPayloadContentType())
                    .attachments(new ArrayList<>(attachmentService.find(msg.getMessageId())))
                    .scheduledAt(Instant.now())
                    .build();
                rabbitTemplate.convertAndSend(
                    RabbitMqConfig.EXCHANGE_EBMS,
                    RabbitMqConfig.ROUTING_OUTBOUND,
                    retryMsg);

                log.info("[RETRY] Herpoging #{} gepubliceerd: messageId={}",
                    msg.getRetryCount(), msg.getMessageId());

            } catch (Exception e) {
                log.error("[RETRY] Herpoging mislukt voor messageId={}: {}",
                    msg.getMessageId(), e.getMessage());
            }
        }
    }

    /**
     * Reconstrueert een {@link EbxmlMessageHeader} uit een gepersisteerd OUTBOUND bericht, zodat
     * {@code OutboundMessageService} de SOAP-envelop bij een herpoging opnieuw kan opbouwen (en
     * indien het profiel dat vereist opnieuw kan ondertekenen/versleutelen). Zonder deze
     * reconstructie ontbreekt de header en wordt de herpoging door {@code OutboundMessageService}
     * direct als ongeldig bericht verworpen.
     */
    private EbxmlMessageHeader buildRetryHeader(EbmsMessageEntity msg) {
        return EbxmlMessageHeader.builder()
            .cpaId(msg.getCpaId())
            .conversationId(msg.getConversationId())
            .from(List.of(PartyId.builder()
                .value(msg.getFromPartyId()).type(msg.getFromPartyType()).build()))
            .fromRole(msg.getFromRole())
            .to(List.of(PartyId.builder()
                .value(msg.getToPartyId()).type(msg.getToPartyType()).build()))
            .toRole(msg.getToRole())
            .service(ServiceType.builder()
                .value(msg.getService()).type(msg.getServiceType()).build())
            .action(msg.getAction())
            .messageInfo(MessageInfo.builder()
                .messageId(msg.getMessageId())
                .timestamp(msg.getTimestamp())
                .refToMessageId(msg.getRefToMessageId())
                .build())
            .ackRequested(msg.isAckRequested() ? AckRequested.builder().build() : null)
            .build();
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    /**
     * Anti-spoofing OIN-validatie (Task: Inbound OIN Validation / Gateway-integratie).
     *
     * <p>De ingress-gateway (Kong/mTLS-terminator) zet het cliëntcertificaat-OIN op de
     * {@code X-Forwarded-Client-OIN} header. Dit is de enige door de infrastructuur
     * geverifieerde identiteit. Deze methode controleert dat die identiteit overeenkomt met
     * het door de afzender zelf opgegeven {@code eb:From}/{@code PartyId} in de SOAP-header –
     * zonder deze check zou een partij zich als een andere partij kunnen voordoen puur door
     * een ander PartyId in de XML te zetten.
     *
     * <p>Gedrag bij ontbrekende header wordt bepaald door
     * {@code ebms.security.enforce-inbound-oin-validation} (standaard {@code true}):
     * <ul>
     *   <li>{@code true}  – bericht wordt afgewezen (fail-closed, aanbevolen in productie)</li>
     *   <li>{@code false} – alleen een waarschuwing gelogd, verwerking gaat door (bijv. voor
     *       omgevingen zonder mTLS-gateway, zoals lokale ontwikkeling)</li>
     * </ul>
     *
     * @throws EbmsException met errorCode {@code SecurityFailure} bij een mismatch of
     *                        ontbrekende header (indien enforced)
     */
    private void validateInboundOin(EbxmlMessageHeader header, String clientOin, String messageId) {
        String fromPartyId = header.getFrom() != null && !header.getFrom().isEmpty()
            ? header.getFrom().get(0).getValue() : null;
        validateInboundOin(fromPartyId, clientOin, messageId);
    }

    private void validateInboundOin(String fromPartyId, String clientOin, String messageId) {

        if (clientOin == null || clientOin.isBlank()) {
            if (enforceInboundOinValidation) {
                rejectSecurityFailure(messageId,
                    "X-Forwarded-Client-OIN header ontbreekt (verplicht conform "
                        + "ebms.security.enforce-inbound-oin-validation=true)");
            } else {
                log.warn("[OIN-ANTISPOOF] X-Forwarded-Client-OIN ontbreekt (enforce=false, "
                    + "verwerking gaat door): messageId={}", messageId);
            }
            return;
        }

        if (fromPartyId == null || !clientOin.equals(fromPartyId)) {
            rejectSecurityFailure(messageId,
                "Gateway-geverifieerd OIN (" + clientOin + ") komt niet overeen met eb:From/PartyId ("
                    + fromPartyId + ") - mogelijke identiteitspoofing");
        }
    }

    /**
     * Gooit een {@link EbmsException} met errorCode {@code SecurityFailure}, die door
     * {@code EbmsMessageProvider} vertaald wordt naar een ebXML SOAP Fault. Persistentie
     * (FAILED-rij) en audit-publicatie gebeuren centraal in de catch-blokken van
     * {@code processInboundMessage()}.
     */
    private void rejectSecurityFailure(String messageId, String reason) {
        log.error("[OIN-ANTISPOOF] Bericht afgewezen: messageId={} reden={}", messageId, reason);
        throw new EbmsException("SecurityFailure", reason);
    }

    private void persistDuplicate(String messageId, EbxmlMessageHeader header) {
        // Origineel bericht blijft ongewijzigd; duplicaat-telling wordt apart bijgehouden
        trackingService.recordDuplicate(messageId);
        publishAudit(AuditEvent.builder()
            .eventType("MESSAGE_DUPLICATE")
            .messageId(messageId)
            .conversationId(header.getConversationId())
            .cpaId(header.getCpaId())
            .result("FAILURE")
            .errorDetail("Duplicate messageId")
            .build());
    }

    private void publishAudit(AuditEvent event) {
        try {
            rabbitTemplate.convertAndSend(
                RabbitMqConfig.EXCHANGE_EBMS,
                RabbitMqConfig.ROUTING_AUDIT,
                event);
        } catch (Exception e) {
            log.warn("Audit-event kon niet gepubliceerd worden: {}", e.getMessage());
        }
    }

    private boolean isSigningCertificate(PartnerCertificateDto certificate) {
        if (certificate == null || certificate.getCertificatePem() == null
                || certificate.getCertificatePem().isBlank()) {
            return false;
        }
        String usage = certificate.getCertificateUsage();
        return usage == null || usage.isBlank()
            || usage.toUpperCase(java.util.Locale.ROOT).contains("SIGNING");
    }
}
