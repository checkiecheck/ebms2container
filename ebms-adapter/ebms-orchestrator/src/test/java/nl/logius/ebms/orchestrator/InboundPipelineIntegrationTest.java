package nl.logius.ebms.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.xml.soap.*;
import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.common.exception.XmlSecurityException;
import nl.logius.ebms.common.model.amqp.AuditEvent;
import nl.logius.ebms.common.model.amqp.EbmsAckEvent;
import nl.logius.ebms.common.model.amqp.EbmsInboundMessage;
import nl.logius.ebms.common.model.cpa.CpaDto;
import nl.logius.ebms.common.model.cpa.PartnerCertificateDto;
import nl.logius.ebms.common.model.ebxml.*;
import nl.logius.ebms.orchestrator.config.RabbitMqConfig;
import nl.logius.ebms.orchestrator.entity.EbmsMessageEntity;
import nl.logius.ebms.orchestrator.entity.MessageDirection;
import nl.logius.ebms.orchestrator.entity.MessageStatus;
import nl.logius.ebms.orchestrator.repository.EbmsMessageRepository;
import nl.logius.ebms.orchestrator.service.CpaValidationResult;
import nl.logius.ebms.orchestrator.service.CpaValidationService;
import nl.logius.ebms.orchestrator.service.CryptoServiceClient;
import nl.logius.ebms.orchestrator.service.InboundQueueRegistry;
import nl.logius.ebms.orchestrator.service.OrchestratorService;
import nl.logius.ebms.orchestrator.soap.SoapHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Integratietest voor de complete inbound ebMS2-pipeline.
 *
 * <p>Test-matrix:
 * <ul>
 *   <li>osb-be    – plaintext → geen crypto, persistentie, AMQP-publish</li>
 *   <li>osb-be-s  – handtekening → verify aangeroepen, geen decrypt</li>
 *   <li>osb-be-e  – versleuteld → decrypt aangeroepen, geen verify op buitenste envelop</li>
 *   <li>osb-rm-e  – versleuteld + ondertekend (buitenste handtekening) → decrypt → verify, rm-ACK</li>
 *   <li>Foutpad   – ongeldige handtekening → XmlSecurityException, geen DB-opslag</li>
 *   <li>Foutpad   – dubbele messageId → DuplicateMessageException</li>
 *   <li>ACK       – SENT → DELIVERED + EbmsAckEvent op ebms.ack.events queue</li>
 * </ul>
 *
 * <p>Externe HTTP-afhankelijkheden ({@link CpaValidationService} en {@link CryptoServiceClient})
 * worden via {@code @MockitoBean} gesimuleerd. PostgreSQL en RabbitMQ draaien in
 * echte Testcontainers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class InboundPipelineIntegrationTest {

    // ── Testcontainers ────────────────────────────────────────────────────────

    @Container
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static RabbitMQContainer rabbitmq =
        new RabbitMQContainer("rabbitmq:3.13-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",      postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);

        registry.add("spring.rabbitmq.host",         rabbitmq::getHost);
        registry.add("spring.rabbitmq.port",         rabbitmq::getAmqpPort);
        registry.add("spring.rabbitmq.username",     rabbitmq::getAdminUsername);
        registry.add("spring.rabbitmq.password",     rabbitmq::getAdminPassword);
        registry.add("spring.rabbitmq.virtual-host", () -> "/");

        // Externe services zijn onbereikbaar in testomgeving – worden gemockt
        registry.add("ebms.cpa-service-url",    () -> "http://localhost:19999");
        registry.add("ebms.crypto-service-url", () -> "http://localhost:19998");
    }

    // ── Spring beans ──────────────────────────────────────────────────────────

    @MockitoBean
    CpaValidationService cpaValidationService;

    @MockitoBean
    CryptoServiceClient cryptoServiceClient;

    @MockitoBean
    nl.logius.ebms.orchestrator.soap.OutboundSoapClient outboundSoapClient;

    @Autowired
    OrchestratorService orchestratorService;

    @Autowired
    nl.logius.ebms.orchestrator.service.InboundQueueRegistry inboundQueueRegistry;

    @Autowired
    EbmsMessageRepository messageRepository;

    @Autowired
    AmqpAdmin amqpAdmin;

    @LocalServerPort
    int port;

    @Autowired
    RabbitTemplate rabbitTemplate;

    @Autowired
    ObjectMapper objectMapper;

    // ── Testconstanten ────────────────────────────────────────────────────────

    private static final String TEST_CPA_ID   = "urn:test:cpa:pipeline";
    private static final String SERVICE_QUEUE =
        nl.logius.ebms.orchestrator.service.InboundQueueRegistry.queueName("urn:test:service");
    private static final String FROM_OIN      = "00000000000000000001";
    private static final String TO_OIN        = "00000000000000000002";
    private static final String CLIENT_OIN    = FROM_OIN;

    // ── Testopzet ─────────────────────────────────────────────────────────────

    @BeforeEach
    void setUp() {
        messageRepository.deleteAll();
        inboundQueueRegistry.ensureQueue("urn:test:service");
        drainQueue(SERVICE_QUEUE);
        drainQueue(RabbitMqConfig.QUEUE_AUDIT);
        drainQueue(RabbitMqConfig.QUEUE_ACK);

        // Standaard: CPA-validatie slaagt
        when(cpaValidationService.validateCpaAndOin(any(), any()))
            .thenReturn(CpaValidationResult.success(
                CpaDto.builder().cpaId(TEST_CPA_ID).status("ACTIVE").cpaXml("<cpa/>").build()));
        when(cpaValidationService.getPartnerCertificates(TEST_CPA_ID, FROM_OIN)).thenReturn(List.of(
            PartnerCertificateDto.builder().cpaId(TEST_CPA_ID).partyId(FROM_OIN)
                .certificatePem("CERT-PEM").certificateUsage("SIGNING").build()));
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 1 – Versleuteld bericht (osb-be-e): decrypt → persist → AMQP
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("Versleuteld bericht: decrypt aangeroepen, ontsleutelde SOAP opgeslagen en gepubliceerd")
    void processInboundMessage_encryptedBody_decryptCalledAndDecryptedSoapPersisted() throws Exception {
        String encryptedSoap = buildSoapXml("msg-enc-001", false, true, false);
        String decryptedSoap = buildSoapXml("msg-enc-001", false, false, false);

        when(cryptoServiceClient.decrypt(eq(encryptedSoap), anyString(), eq("msg-enc-001")))
            .thenReturn(decryptedSoap);

        SOAPMessage request = parseSoap(encryptedSoap);
        EbxmlMessageHeader header = buildHeader("msg-enc-001", "conv-enc-001", null);

        orchestratorService.processInboundMessage(request, header, encryptedSoap, CLIENT_OIN);

        // Crypto: decrypt JA, verify NEE (geen handtekening op buitenste envelop)
        verify(cryptoServiceClient).decrypt(eq(encryptedSoap), anyString(), eq("msg-enc-001"));
        verify(cryptoServiceClient, never()).verifyAgainstCertificates(any(), any(), any());

        // DB: ontsleuteld bericht opgeslagen
        EbmsMessageEntity entity = messageRepository.findByMessageIdAndDirection("msg-enc-001", MessageDirection.INBOUND).orElseThrow();
        assertThat(entity.getStatus()).isEqualTo(MessageStatus.DELIVERED);
        assertThat(entity.getTargetQueue()).isEqualTo(SERVICE_QUEUE);
        assertThat(entity.getRawSoapXml()).isEqualTo(decryptedSoap);
        assertThat(entity.getDirection()).isEqualTo(MessageDirection.INBOUND);
        assertThat(entity.getCpaId()).isEqualTo(TEST_CPA_ID);
        assertThat(entity.getFromPartyId()).isEqualTo(FROM_OIN);
        assertThat(entity.getToPartyId()).isEqualTo(TO_OIN);

        // AMQP: inbound-queue bevat ontsleuteld bericht
        EbmsInboundMessage inboundMsg = receiveFromQueue(SERVICE_QUEUE, EbmsInboundMessage.class);
        assertThat(inboundMsg).isNotNull();
        assertThat(inboundMsg.getMessageId()).isEqualTo("msg-enc-001");
        assertThat(inboundMsg.getRawSoapXml()).isEqualTo(decryptedSoap);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 2 – Ondertekend bericht (osb-be-s): verify → persist → AMQP
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("Ondertekend bericht: verify aangeroepen, decrypt NIET, originele SOAP opgeslagen")
    void processInboundMessage_signedBody_verifyCalledWithoutDecrypt() throws Exception {
        String signedSoap = buildSoapXml("msg-sig-001", true, false, false);

        when(cryptoServiceClient.verifyAgainstCertificates(eq(signedSoap), eq("msg-sig-001"), anyList()))
            .thenReturn(true);

        SOAPMessage request = parseSoap(signedSoap);
        EbxmlMessageHeader header = buildHeader("msg-sig-001", "conv-msg-sig-001", null);

        orchestratorService.processInboundMessage(request, header, signedSoap, CLIENT_OIN);

        // Crypto: verify JA (met originele SOAP), decrypt NEE
        verify(cryptoServiceClient, never()).decrypt(any(), any(), any());
        verify(cryptoServiceClient).verifyAgainstCertificates(eq(signedSoap), eq("msg-sig-001"), anyList());

        // DB: originele (niet-gewijzigde) SOAP opgeslagen
        EbmsMessageEntity entity = messageRepository.findByMessageIdAndDirection("msg-sig-001", MessageDirection.INBOUND).orElseThrow();
        assertThat(entity.getStatus()).isEqualTo(MessageStatus.DELIVERED);
        assertThat(entity.getRawSoapXml()).isEqualTo(signedSoap);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 3 – Versleuteld + ondertekend (osb-rm-e): decrypt EERST, dan verify
    //          met de ontsleutelde XML. RM-ACK teruggegeven.
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("osb-rm-e: decrypt eerst, dan verify met decrypted SOAP, volgorde gegarandeerd")
    void processInboundMessage_encryptedAndSigned_decryptThenVerifyInOrder() throws Exception {
        // Buitenste envelop: signature in header + versleuteld body
        String encSignedSoap  = buildSoapXml("msg-full-001", true, true, true);
        // Na decryptie: body is leesbaar, signature blijft in header
        String decryptedSoap  = buildSoapXml("msg-full-001", true, false, true);

        when(cryptoServiceClient.decrypt(eq(encSignedSoap), anyString(), eq("msg-full-001")))
            .thenReturn(decryptedSoap);
        when(cryptoServiceClient.verifyAgainstCertificates(eq(decryptedSoap), eq("msg-full-001"), anyList()))
            .thenReturn(true);

        SOAPMessage request = parseSoap(encSignedSoap);
        AckRequested ackRequested = AckRequested.builder().mustUnderstand(true).signed(false).build();
        EbxmlMessageHeader header = buildHeader("msg-full-001", "conv-msg-full-001", ackRequested);

        SOAPMessage response = orchestratorService.processInboundMessage(
            request, header, encSignedSoap, CLIENT_OIN);

        // Volgorde: decrypt vóór verify
        InOrder inOrder = inOrder(cryptoServiceClient);
        inOrder.verify(cryptoServiceClient)
            .decrypt(eq(encSignedSoap), anyString(), eq("msg-full-001"));
        inOrder.verify(cryptoServiceClient)
            .verifyAgainstCertificates(eq(decryptedSoap), eq("msg-full-001"), anyList());

        // DB: ontsleutelde SOAP opgeslagen, ackRequested=true
        EbmsMessageEntity entity = messageRepository.findByMessageIdAndDirection("msg-full-001", MessageDirection.INBOUND).orElseThrow();
        assertThat(entity.getStatus()).isEqualTo(MessageStatus.DELIVERED);
        assertThat(entity.getRawSoapXml()).isEqualTo(decryptedSoap);
        assertThat(entity.isAckRequested()).isTrue();

        // AMQP: ontsleutelde XML gepubliceerd
        EbmsInboundMessage inboundMsg = receiveFromQueue(
            SERVICE_QUEUE, EbmsInboundMessage.class);
        assertThat(inboundMsg.getMessageId()).isEqualTo("msg-full-001");
        assertThat(inboundMsg.getRawSoapXml()).isEqualTo(decryptedSoap);

        // Response: SOAP ACK (geen SOAP fault)
        assertThat(response.getSOAPBody().hasFault()).isFalse();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 4 – Plaintext bericht (osb-be): geen crypto
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("osb-be plaintext: geen crypto-aanroepen, bericht opgeslagen en gepubliceerd")
    void processInboundMessage_plainTextBestEffort_noCryptoOperations() throws Exception {
        String rawSoap = buildSoapXml("msg-plain-001", false, false, false);

        SOAPMessage request = parseSoap(rawSoap);
        EbxmlMessageHeader header = buildHeader("msg-plain-001", "conv-msg-plain-001", null);

        orchestratorService.processInboundMessage(request, header, rawSoap, CLIENT_OIN);

        // Geen enkele crypto-aanroep
        verifyNoInteractions(cryptoServiceClient);

        // DB: bericht aanwezig
        assertThat(messageRepository.existsByMessageId("msg-plain-001")).isTrue();

        // AMQP
        EbmsInboundMessage inboundMsg = receiveFromQueue(
            SERVICE_QUEUE, EbmsInboundMessage.class);
        assertThat(inboundMsg).isNotNull();
        assertThat(inboundMsg.getMessageId()).isEqualTo("msg-plain-001");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 5 – Ongeldige handtekening: XmlSecurityException, geen DB-opslag
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("Ongeldige handtekening: XmlSecurityException gegooid, bericht opgeslagen als FAILED (zichtbaar in ebms_message/UI)")
    void processInboundMessage_invalidSignature_persistsAsFailed() throws Exception {
        String signedSoap = buildSoapXml("msg-badsig-001", true, false, false);

        when(cryptoServiceClient.verifyAgainstCertificates(any(), any(), anyList()))
            .thenThrow(new XmlSecurityException("Handtekening ongeldig: digest-mismatch"));

        SOAPMessage request = parseSoap(signedSoap);
        EbxmlMessageHeader header = buildHeader("msg-badsig-001", "conv-msg-badsig-001", null);

        assertThatThrownBy(() ->
            orchestratorService.processInboundMessage(request, header, signedSoap, CLIENT_OIN))
            .isInstanceOf(XmlSecurityException.class)
            .hasMessageContaining("Handtekening ongeldig");

        // Bericht MOET zichtbaar zijn als FAILED (regressie-fix: voorheen spoorloos verdwenen
        // door de @Transactional-rollback die ook de PROCESSING-rij terugdraaide).
        EbmsMessageEntity failed = messageRepository.findByMessageIdAndDirection("msg-badsig-001", MessageDirection.INBOUND).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(MessageStatus.FAILED);
        assertThat(failed.getErrorMessage()).contains("Handtekening ongeldig");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 6 – Duplicate-suppression
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("Dubbele messageId: exception NIET doorgeworpen; response wordt geregenereerd (Gap 1, iteration_30)")
    void processInboundMessage_duplicateMessageId_returnsRegeneratedResponse() throws Exception {
        // AckRequested aanwezig zodat een geldige ACK/response terugkomt bij de duplicaat-aanbieding.
        String rawSoap = buildSoapXml("msg-dup-001", false, false, true);
        AckRequested ackReq = AckRequested.builder().mustUnderstand(true).signed(false).build();
        EbxmlMessageHeader header = buildHeader("msg-dup-001", "conv-msg-dup-001", ackReq);

        // Eerste verwerking: slaagt
        SOAPMessage first = orchestratorService.processInboundMessage(
            parseSoap(rawSoap), header, rawSoap, CLIENT_OIN);
        assertThat(first).isNotNull();
        assertThat(first.getSOAPBody().hasFault()).isFalse();

        // Tweede verwerking: zelfde messageId - GOOIT GEEN EXCEPTION MEER
        // (iteration_30: DuplicateMessageException wordt intern gevangen en de eerder gegenereerde
        // respons wordt opnieuw opgebouwd i.p.v. een DuplicateElimination-fault).
        SOAPMessage second = orchestratorService.processInboundMessage(
            parseSoap(rawSoap), header, rawSoap, CLIENT_OIN);
        assertThat(second).isNotNull();
        assertThat(second.getSOAPBody().hasFault()).isFalse();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 7 – CPA-validatie geblokkeerd
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("CPA-validatie mislukt: EbmsException gegooid, bericht opgeslagen als FAILED, geen crypto")
    void processInboundMessage_cpaValidationFails_persistsAsFailedWithoutCrypto() throws Exception {
        when(cpaValidationService.validateCpaAndOin(any(), any()))
            .thenReturn(CpaValidationResult.failure("CPA niet gevonden: urn:onbekend:cpa"));

        String rawSoap = buildSoapXml("msg-cpablock-001", false, false, false);
        EbxmlMessageHeader header = buildHeader("msg-cpablock-001", "conv-msg-cpablock-001", null);

        assertThatThrownBy(() ->
            orchestratorService.processInboundMessage(parseSoap(rawSoap), header, rawSoap, CLIENT_OIN))
            .isInstanceOf(nl.logius.ebms.common.exception.EbmsException.class);

        verifyNoInteractions(cryptoServiceClient);

        // Bericht MOET zichtbaar zijn als FAILED (regressie-fix, zie test hierboven).
        EbmsMessageEntity failed = messageRepository.findByMessageIdAndDirection("msg-cpablock-001", MessageDirection.INBOUND).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(MessageStatus.FAILED);
        assertThat(failed.getErrorMessage()).contains("CPA niet gevonden");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 8 – ACK-afhandeling: SENT → DELIVERED + EbmsAckEvent publicatie
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("ACK ontvangen: SENT→DELIVERED status-overgang en EbmsAckEvent op ack-queue")
    void handleAcknowledgment_sentMessage_transitionsToDeliveredAndPublishesAckEvent() throws Exception {
        // Opslaan van een eerder verzonden rm-bericht (status=SENT)
        messageRepository.save(buildSentOutboundEntity("msg-ack-001"));

        orchestratorService.handleAcknowledgment(
            "msg-ack-001", null, "ack-001", false, TEST_CPA_ID, TO_OIN, TO_OIN);

        // DB: SENT → DELIVERED
        EbmsMessageEntity updated = messageRepository.findByMessageIdAndDirection("msg-ack-001", MessageDirection.OUTBOUND).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(MessageStatus.DELIVERED);

        // AMQP: EbmsAckEvent op ebms.ack.events
        EbmsAckEvent ackEvent = receiveFromQueue(RabbitMqConfig.QUEUE_ACK, EbmsAckEvent.class);
        assertThat(ackEvent).isNotNull();
        assertThat(ackEvent.getMessageId()).isEqualTo("msg-ack-001");
        assertThat(ackEvent.getCpaId()).isEqualTo(TEST_CPA_ID);
        assertThat(ackEvent.getAckSenderPartyId()).isEqualTo(TO_OIN); // degene die de ACK stuurde
        assertThat(ackEvent.getAcknowledgedAt()).isNotNull();
    }

    @Test
    @DisplayName("ACK voor niet-SENT bericht: geen DB-mutatie, geen exception (dubbele ACK)")
    void handleAcknowledgment_unknownMessageId_noExceptionNoStateChange() {
        // Bericht bestaat niet in DB
        assertThatCode(() -> orchestratorService.handleAcknowledgment(
            "msg-nonexistent-001", null, "ack-x", false, TEST_CPA_ID, TO_OIN, TO_OIN))
            .doesNotThrowAnyException();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 9 – Audit-events
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("Succesvol verwerkt bericht: AuditEvent 'MESSAGE_RECEIVED' gepubliceerd")
    void processInboundMessage_success_publishesAuditEvent() throws Exception {
        String rawSoap = buildSoapXml("msg-audit-001", false, false, false);
        EbxmlMessageHeader header = buildHeader("msg-audit-001", "conv-msg-audit-001", null);

        orchestratorService.processInboundMessage(parseSoap(rawSoap), header, rawSoap, CLIENT_OIN);

        AuditEvent auditEvent = receiveFromQueue(RabbitMqConfig.QUEUE_AUDIT, AuditEvent.class);
        assertThat(auditEvent).isNotNull();
        assertThat(auditEvent.getEventType()).isEqualTo("MESSAGE_RECEIVED");
        assertThat(auditEvent.getMessageId()).isEqualTo("msg-audit-001");
        assertThat(auditEvent.getCpaId()).isEqualTo(TEST_CPA_ID);
        assertThat(auditEvent.getResult()).isEqualTo("SUCCESS");
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 10 – Routering per service (echte broker)
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("Twee services: elk bericht belandt alleen op de eigen queue, met headers en target_queue; DLQ vangt afgewezen bericht")
    void routing_twoServices_landInSeparateQueuesAndRejectsGoToDlq() throws Exception {
        String svcA = "urn:test:service:route-a";
        String svcB = "urn:test:service:route-b";
        String queueA = InboundQueueRegistry.queueName(svcA);
        String queueB = InboundQueueRegistry.queueName(svcB);

        orchestratorService.processInboundMessage(parseSoap(buildSoapXml("msg-a-1", false, false, false)),
            headerFor("msg-a-1", svcA, "TestAction", TO_OIN), "<raw/>", CLIENT_OIN);
        orchestratorService.processInboundMessage(parseSoap(buildSoapXml("msg-b-1", false, false, false)),
            headerFor("msg-b-1", svcB, "TestAction", TO_OIN), "<raw/>", CLIENT_OIN);

        Message onA = rabbitTemplate.receive(queueA, 5_000);
        Message onB = rabbitTemplate.receive(queueB, 5_000);
        assertThat(onA).isNotNull();
        assertThat(onB).isNotNull();
        assertThat(onA.getMessageProperties().getHeaders())
            .containsEntry("service", svcA).containsEntry("messageId", "msg-a-1")
            .containsEntry("cpaId", TEST_CPA_ID);
        assertThat(objectMapper.readValue(onB.getBody(), EbmsInboundMessage.class).getTargetQueue())
            .isEqualTo(queueB);
        assertThat(rabbitTemplate.receive(queueA, 300)).isNull();
        assertThat(rabbitTemplate.receive(queueB, 300)).isNull();

        assertThat(messageRepository.findByMessageIdAndDirection("msg-a-1", MessageDirection.INBOUND)
            .orElseThrow().getTargetQueue()).isEqualTo(queueA);

        // App wijst een bericht af (nack zonder requeue) -> eigen DLQ
        orchestratorService.processInboundMessage(parseSoap(buildSoapXml("msg-a-2", false, false, false)),
            headerFor("msg-a-2", svcA, "TestAction", TO_OIN), "<raw/>", CLIENT_OIN);
        rabbitTemplate.execute(channel -> {
            var response = channel.basicGet(queueA, false);
            channel.basicNack(response.getEnvelope().getDeliveryTag(), false, false);
            return null;
        });
        assertThat(rabbitTemplate.receive("ebms.inbound.dlq.svc." + svcA, 5_000)).isNotNull();
    }

    @Test
    @DisplayName("Service niet in CPA (CanReceive): afgewezen als ValueNotRecognized, FAILED, en er wordt GEEN queue aangemaakt")
    void routing_serviceNotInCpa_rejectedWithoutCreatingQueue() throws Exception {
        String unknown = "urn:test:service:unknown";
        when(cpaValidationService.getOutboundRoute(eq(TEST_CPA_ID), any(), any(), eq(unknown), any(), any(), any(), any()))
            .thenThrow(new EbmsException("ROUTE_NOT_FOUND", "geen route"));

        assertThatThrownBy(() -> orchestratorService.processInboundMessage(
                parseSoap(buildSoapXml("msg-unk-1", false, false, false)),
                headerFor("msg-unk-1", unknown, "TestAction", TO_OIN), "<raw/>", CLIENT_OIN))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("ValueNotRecognized"));

        assertThat(messageRepository.findByMessageIdAndDirection("msg-unk-1", MessageDirection.INBOUND)
            .orElseThrow().getStatus()).isEqualTo(MessageStatus.FAILED);
        assertThat(amqpAdmin.getQueueProperties(InboundQueueRegistry.queueName(unknown))).isNull();
    }

    @Test
    @DisplayName("Async Pong (ebMS-systeemservice): PROCESSED, correleerbaar via RefToMessageId, nooit een BO-queue")
    void routing_pong_isProcessedCorrelatedAndNeverQueued() throws Exception {
        EbxmlMessageHeader pong = headerFor("pong-1", SoapHelper.EBXML_PING_SERVICE, "Pong", TO_OIN);
        pong.getMessageInfo().setRefToMessageId("ping-1");

        orchestratorService.processInboundMessage(
            parseSoap(buildSoapXml("pong-1", false, false, false)), pong, "<raw/>", CLIENT_OIN);

        EbmsMessageEntity stored = messageRepository
            .findFirstByRefToMessageIdAndDirection("ping-1", MessageDirection.INBOUND).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(MessageStatus.PROCESSED);
        assertThat(stored.getTargetQueue()).isNull();
        assertThat(amqpAdmin.getQueueProperties(InboundQueueRegistry.queueName(SoapHelper.EBXML_PING_SERVICE)))
            .isNull();
    }

    @Test
    @DisplayName("Queue verdwijnt na declaratie: broker geeft bericht terug -> TEMPORARY_FAILURE (geen ACK, geen verlies); retry herstelt")
    void routing_queueDisappears_returnedThenRetrySucceeds() throws Exception {
        String svc = "urn:test:service:vanishing";
        String queue = InboundQueueRegistry.queueName(svc);
        orchestratorService.processInboundMessage(parseSoap(buildSoapXml("msg-van-1", false, false, false)),
            headerFor("msg-van-1", svc, "TestAction", TO_OIN), "<raw/>", CLIENT_OIN);
        assertThat(rabbitTemplate.receive(queue, 5_000)).isNotNull();
        amqpAdmin.deleteQueue(queue);

        EbxmlMessageHeader second = headerFor("msg-van-2", svc, "TestAction", TO_OIN);
        assertThatThrownBy(() -> orchestratorService.processInboundMessage(
                parseSoap(buildSoapXml("msg-van-2", false, false, false)), second, "<raw/>", CLIENT_OIN))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("TEMPORARY_FAILURE"));
        EbmsMessageEntity afterFailure = messageRepository
            .findByMessageIdAndDirection("msg-van-2", MessageDirection.INBOUND).orElseThrow();
        assertThat(afterFailure.getStatus()).isEqualTo(MessageStatus.RECEIVED);

        // Retry van de partner: queue wordt opnieuw gedeclareerd, bericht komt aan
        orchestratorService.processInboundMessage(
            parseSoap(buildSoapXml("msg-van-2", false, false, false)), second, "<raw/>", CLIENT_OIN);
        assertThat(rabbitTemplate.receive(queue, 5_000)).isNotNull();
        assertThat(messageRepository.findByMessageIdAndDirection("msg-van-2", MessageDirection.INBOUND)
            .orElseThrow().getStatus()).isEqualTo(MessageStatus.DELIVERED);
    }

    @Test
    @DisplayName("Volle queue (reject-publish): broker nack -> TEMPORARY_FAILURE (partner probeert opnieuw); na leegmaken slaagt de retry")
    void routing_fullQueue_rejectPublishGivesTemporaryFailureThenRecovers() throws Exception {
        String svc = "urn:test:service:full";
        String queue = InboundQueueRegistry.queueName(svc);
        ReflectionTestUtils.setField(inboundQueueRegistry, "maxLengthBytes", 6_000L);
        try {
            int accepted = 0;
            String rejectedId = null;
            for (int i = 0; i < 30 && rejectedId == null; i++) {
                String id = "msg-full-" + i;
                try {
                    orchestratorService.processInboundMessage(parseSoap(buildSoapXml(id, false, false, false)),
                        headerFor(id, svc, "TestAction", TO_OIN), "<raw/>", CLIENT_OIN);
                    accepted++;
                } catch (EbmsException e) {
                    assertThat(e.getErrorCode()).isEqualTo("TEMPORARY_FAILURE");
                    rejectedId = id;
                }
            }
            assertThat(accepted).as("eerste berichten passen nog in de queue").isGreaterThan(0);
            assertThat(rejectedId).as("de queue moet op enig moment vol raken").isNotNull();
            assertThat(messageRepository.findByMessageIdAndDirection(rejectedId, MessageDirection.INBOUND)
                .orElseThrow().getStatus()).isEqualTo(MessageStatus.RECEIVED);

            drainQueue(queue);
            orchestratorService.processInboundMessage(parseSoap(buildSoapXml(rejectedId, false, false, false)),
                headerFor(rejectedId, svc, "TestAction", TO_OIN), "<raw/>", CLIENT_OIN);
            assertThat(rabbitTemplate.receive(queue, 5_000)).isNotNull();
        } finally {
            ReflectionTestUtils.setField(inboundQueueRegistry, "maxLengthBytes", 0L);
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Test 11 – Volledig HTTP-pad (CXF endpoint -> provider -> pipeline -> queue)
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    @DisplayName("HTTP POST naar /services/ebms: business-bericht op service-queue; Pong via HTTP wordt PROCESSED en niet gequeued")
    void http_businessMessageAndPong_flowThroughEndpoint() throws Exception {
        String svc = "urn:test:service:http";
        String businessXml = buildSoapXml("msg-http-1", svc, "TestAction", false, false, false);

        assertThat(postSoap(businessXml).statusCode()).isEqualTo(200);

        Message queued = rabbitTemplate.receive(InboundQueueRegistry.queueName(svc), 5_000);
        assertThat(queued).isNotNull();
        assertThat(objectMapper.readValue(queued.getBody(), EbmsInboundMessage.class).getMessageId())
            .isEqualTo("msg-http-1");
        assertThat(messageRepository.findByMessageIdAndDirection("msg-http-1", MessageDirection.INBOUND)
            .orElseThrow().getStatus()).isEqualTo(MessageStatus.DELIVERED);

        String pongXml = buildSoapXml("pong-http-1", SoapHelper.EBXML_PING_SERVICE, "Pong", false, false, false);
        assertThat(postSoap(pongXml).statusCode()).isEqualTo(200);
        assertThat(messageRepository.findByMessageIdAndDirection("pong-http-1", MessageDirection.INBOUND)
            .orElseThrow().getStatus()).isEqualTo(MessageStatus.PROCESSED);
        assertThat(amqpAdmin.getQueueProperties(InboundQueueRegistry.queueName(SoapHelper.EBXML_PING_SERVICE)))
            .isNull();
    }

    @Test
    @DisplayName("Round-trip: HTTP inbound -> service-queue -> BO-app antwoordt via outbound-queue -> verzonden naar partner, zelfde conversatie")
    void roundTrip_inboundToBoAppAndOutboundReply() throws Exception {
        String svc = "urn:test:service:roundtrip";
        String queue = InboundQueueRegistry.queueName(svc);
        String replyEndpoint = "https://partner.example/ebms";
        when(cpaValidationService.getOutboundRoute(eq(TEST_CPA_ID), eq(TO_OIN), eq(FROM_OIN), eq(svc),
                any(), eq("Reply"), any(), any()))
            .thenReturn(nl.logius.ebms.common.model.cpa.OutboundRouteDto.builder()
                .cpaId(TEST_CPA_ID).fromPartyId(TO_OIN).toPartyId(FROM_OIN).service(svc).action("Reply")
                .fromRole("aanbieder").toRole("afnemer")
                .channel(nl.logius.ebms.common.model.cpa.DeliveryChannelDto.builder()
                    .cpaId(TEST_CPA_ID).partyId(FROM_OIN).channelId("ch-1").dkProfile("osb-be")
                    .endpointUrl(replyEndpoint).persistDuration(86_400).build())
                .build());

        // 1. Partner levert aan via HTTP
        assertThat(postSoap(buildSoapXml("rt-in-1", svc, "Request", false, false, false)).statusCode())
            .isEqualTo(200);

        // 2. BO-app leest van de service-queue en antwoordt via de outbound-queue
        EbmsInboundMessage received = receiveFromQueue(queue, EbmsInboundMessage.class);
        assertThat(received).isNotNull();
        EbxmlMessageHeader reply = headerFor("rt-out-1", svc, "Reply", FROM_OIN);
        reply.setConversationId(received.getConversationId());
        reply.setFrom(List.of(PartyId.builder().value(TO_OIN).build()));
        reply.getMessageInfo().setRefToMessageId(received.getMessageId());
        rabbitTemplate.convertAndSend(RabbitMqConfig.EXCHANGE_EBMS, RabbitMqConfig.ROUTING_OUTBOUND,
            nl.logius.ebms.common.model.amqp.EbmsOutboundMessage.builder()
                .messageId("rt-out-1").header(reply).build());

        // 3. Orchestrator verstuurt het antwoord naar het partner-endpoint
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(15)).untilAsserted(() ->
            assertThat(messageRepository.findByMessageIdAndDirection("rt-out-1", MessageDirection.OUTBOUND)
                .orElseThrow().getStatus()).isEqualTo(MessageStatus.DELIVERED));
        var sentXml = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(outboundSoapClient).send(eq(replyEndpoint), sentXml.capture(), eq(TEST_CPA_ID), eq(TO_OIN), eq(FROM_OIN));
        assertThat(sentXml.getValue()).contains("rt-in-1", received.getConversationId());

        // 4. Beide kanten staan in dezelfde conversatie in de berichtenhistorie
        assertThat(messageRepository.findByConversationId(received.getConversationId()))
            .extracting(EbmsMessageEntity::getDirection, EbmsMessageEntity::getStatus)
            .containsExactlyInAnyOrder(
                tuple(MessageDirection.INBOUND, MessageStatus.DELIVERED),
                tuple(MessageDirection.OUTBOUND, MessageStatus.DELIVERED));
    }

    private java.net.http.HttpResponse<String> postSoap(String xml) throws Exception {
        return java.net.http.HttpClient.newHttpClient().send(
            java.net.http.HttpRequest.newBuilder(
                    java.net.URI.create("http://localhost:" + port + "/services/ebms"))
                .header("Content-Type", "text/xml; charset=UTF-8")
                .header("SOAPAction", "\"ebXML\"")
                .header("X-Forwarded-Client-OIN", CLIENT_OIN)
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(xml))
                .build(),
            java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    private EbxmlMessageHeader headerFor(String messageId, String service, String action, String toParty) {
        EbxmlMessageHeader header = buildHeader(messageId, "conv-" + messageId, null);
        header.setService(ServiceType.builder().value(service).build());
        header.setAction(action);
        header.setTo(List.of(PartyId.builder().value(toParty).build()));
        return header;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Bouw-helpers voor SOAP-berichten
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Construeert een minimale, syntactisch correcte ebMS2 SOAP-envelop.
     *
     * @param messageId het ebXML MessageId
     * @param withSig   voeg gesimuleerde {@code ds:Signature} toe in de SOAP-header
     * @param withEnc   voeg gesimuleerde {@code xenc:EncryptedData} toe in de SOAP-body
     * @param withAck   voeg {@code AckRequested} toe in de SOAP-header
     */
    private String buildSoapXml(String messageId, boolean withSig,
                                  boolean withEnc, boolean withAck) throws Exception {
        return buildSoapXml(messageId, "urn:test:service", "TestAction", withSig, withEnc, withAck);
    }

    private String buildSoapXml(String messageId, String service, String action, boolean withSig,
                                  boolean withEnc, boolean withAck) throws Exception {
        MessageFactory mf   = MessageFactory.newInstance();
        SOAPMessage   msg   = mf.createMessage();
        SOAPEnvelope  env   = msg.getSOAPPart().getEnvelope();
        SOAPHeader    sh    = msg.getSOAPHeader();
        SOAPBody      body  = msg.getSOAPBody();

        final String NS = SoapHelper.EBXML_MSG_NS;

        // ── ebXML MessageHeader ───────────────────────────────────────────
        SOAPElement mh = sh.addChildElement("MessageHeader", "eb", NS);
        mh.addAttribute(env.createName("mustUnderstand", "SOAP-ENV", SoapHelper.SOAP_ENV_NS), "1");
        mh.addAttribute(env.createName("version", "eb", NS), "2.0");

        SOAPElement from = mh.addChildElement("From", "eb", NS);
        from.addChildElement("PartyId", "eb", NS).addTextNode(FROM_OIN);

        SOAPElement to = mh.addChildElement("To", "eb", NS);
        to.addChildElement("PartyId", "eb", NS).addTextNode(TO_OIN);

        mh.addChildElement("CPAId",          "eb", NS).addTextNode(TEST_CPA_ID);
        mh.addChildElement("ConversationId", "eb", NS).addTextNode("conv-" + messageId);

        SOAPElement svc = mh.addChildElement("Service", "eb", NS);
        svc.addTextNode(service);

        mh.addChildElement("Action", "eb", NS).addTextNode(action);

        SOAPElement mi = mh.addChildElement("MessageData", "eb", NS);
        mi.addChildElement("Timestamp", "eb", NS).addTextNode(Instant.now().toString());
        mi.addChildElement("MessageId",  "eb", NS).addTextNode(messageId);

        // ── XML-DSig Signature (gesimuleerd – leeg element voor detectie) ─
        if (withSig) {
            sh.addChildElement("Signature", "ds", "http://www.w3.org/2000/09/xmldsig#");
        }

        // ── AckRequested (rm-profielen) ───────────────────────────────────
        if (withAck) {
            SOAPElement ackReq = sh.addChildElement("AckRequested", "eb", NS);
            ackReq.addAttribute(env.createName("mustUnderstand", "SOAP-ENV", SoapHelper.SOAP_ENV_NS), "1");
            ackReq.addAttribute(env.createName("signed", "eb", NS), "false");
        }

        // ── XML-Enc EncryptedData (gesimuleerd) of normale payload ────────
        if (withEnc) {
            body.addChildElement("EncryptedData", "xenc", "http://www.w3.org/2001/04/xmlenc#");
        } else {
            body.addChildElement("TestPayload", "tst", "urn:test:payload")
                .addTextNode("Testinhoud-" + messageId);
        }

        msg.saveChanges();
        return soapToString(msg);
    }

    private SOAPMessage parseSoap(String xml) throws Exception {
        return MessageFactory.newInstance().createMessage(
            new MimeHeaders(),
            new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    private String soapToString(SOAPMessage msg) throws Exception {
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            msg.writeTo(baos);
            return baos.toString(StandardCharsets.UTF_8);
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Bouw-helper voor EbxmlMessageHeader
    // ═══════════════════════════════════════════════════════════════════════════

    private EbxmlMessageHeader buildHeader(String messageId, String conversationId,
                                            AckRequested ackRequested) {
        return EbxmlMessageHeader.builder()
            .cpaId(TEST_CPA_ID)
            .conversationId(conversationId)
            .from(List.of(
                PartyId.builder()
                    .value(FROM_OIN)
                    .type("urn:oasis:names:tc:ebcore:partyid-type:iso6523:0190")
                    .build()))
            .fromRole("aanbieder")
            .to(List.of(
                PartyId.builder()
                    .value(TO_OIN)
                    .type("urn:oasis:names:tc:ebcore:partyid-type:iso6523:0190")
                    .build()))
            .toRole("afnemer")
            .service(ServiceType.builder().value("urn:test:service").build())
            .action("TestAction")
            .messageInfo(MessageInfo.builder()
                .messageId(messageId)
                .timestamp(Instant.now())
                .build())
            .ackRequested(ackRequested)
            .build();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // Bouw-helper voor uitgaand SENT-bericht (ACK-scenario)
    // ═══════════════════════════════════════════════════════════════════════════

    private EbmsMessageEntity buildSentOutboundEntity(String messageId) {
        return EbmsMessageEntity.builder()
            .messageId(messageId)
            .conversationId("conv-" + messageId)
            .cpaId(TEST_CPA_ID)
            .fromPartyId(FROM_OIN)
            .toPartyId(TO_OIN)
            .service("urn:test:service")
            .action("TestAction")
            .direction(MessageDirection.OUTBOUND)
            .status(MessageStatus.SENT)
            .ackRequested(true)
            .timestamp(Instant.now())
            .rawSoapXml("<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body/></soap:Envelope>")
            .build();
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // AMQP hulpfuncties
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Leest één bericht van de opgegeven RabbitMQ-queue (timeout 5 seconden).
     * Deserialiseert de JSON-body naar het opgegeven type.
     *
     * @return gedeserialiseerd bericht of {@code null} als de queue leeg blijft
     */
    private <T> T receiveFromQueue(String queueName, Class<T> type) throws Exception {
        Message amqpMsg = rabbitTemplate.receive(queueName, 5_000);
        if (amqpMsg == null) return null;
        return objectMapper.readValue(amqpMsg.getBody(), type);
    }

    /** Leegt een queue van eventuele resten van vorige tests. */
    private void drainQueue(String queueName) {
        Message msg;
        do {
            msg = rabbitTemplate.receive(queueName, 200);
        } while (msg != null);
    }
}
