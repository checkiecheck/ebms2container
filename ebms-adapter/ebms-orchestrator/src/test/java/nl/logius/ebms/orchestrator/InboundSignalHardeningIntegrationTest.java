package nl.logius.ebms.orchestrator;

import jakarta.xml.soap.SOAPElement;
import jakarta.xml.soap.SOAPMessage;
import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.common.model.cpa.CpaDto;
import nl.logius.ebms.common.model.cpa.DeliveryChannelDto;
import nl.logius.ebms.common.model.cpa.OutboundRouteDto;
import nl.logius.ebms.common.model.cpa.PartnerCertificateDto;
import nl.logius.ebms.common.model.ebxml.EbxmlMessageHeader;
import nl.logius.ebms.common.model.ebxml.MessageInfo;
import nl.logius.ebms.common.model.ebxml.PartyId;
import nl.logius.ebms.common.model.ebxml.ServiceType;
import nl.logius.ebms.orchestrator.entity.EbmsMessageEntity;
import nl.logius.ebms.orchestrator.entity.MessageDirection;
import nl.logius.ebms.orchestrator.entity.MessageStatus;
import nl.logius.ebms.orchestrator.repository.EbmsMessageRepository;
import nl.logius.ebms.orchestrator.service.CpaValidationResult;
import nl.logius.ebms.orchestrator.service.CpaValidationService;
import nl.logius.ebms.orchestrator.service.CryptoServiceClient;
import nl.logius.ebms.orchestrator.service.OrchestratorService;
import nl.logius.ebms.orchestrator.soap.SoapHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cache.CacheManager;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * Hardening-tests voor het inbound signaalpad (ACK, Ping, MessageError) via het echte HTTP-endpoint.
 *
 * <p>Elke test beschrijft het GEWENSTE gedrag. Tests met "(gewenst)" in de naam falen bewust zolang
 * het gat in {@code EbmsMessageProvider}/{@code OrchestratorService} niet is gedicht; de
 * controle-tests ("(controle)") beschermen het bestaande, correcte gedrag.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class InboundSignalHardeningIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static RabbitMQContainer rabbitmq = new RabbitMQContainer("rabbitmq:3.13-alpine");

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.rabbitmq.host", rabbitmq::getHost);
        registry.add("spring.rabbitmq.port", rabbitmq::getAmqpPort);
        registry.add("spring.rabbitmq.username", rabbitmq::getAdminUsername);
        registry.add("spring.rabbitmq.password", rabbitmq::getAdminPassword);
        registry.add("spring.rabbitmq.virtual-host", () -> "/");
        registry.add("ebms.cpa-service-url", () -> "http://localhost:19999");
        registry.add("ebms.crypto-service-url", () -> "http://localhost:19998");
    }

    @MockitoBean
    CpaValidationService cpaValidationService;

    @MockitoBean
    CryptoServiceClient cryptoServiceClient;

    @Autowired
    EbmsMessageRepository messageRepository;

    @Autowired
    SoapHelper soapHelper;

    @Autowired
    OrchestratorService orchestratorService;

    @Autowired
    CacheManager cacheManager;

    @LocalServerPort
    int port;

    private static final String CPA = "urn:test:cpa:signals";
    private static final String OTHER_CPA = "urn:test:cpa:other";
    private static final String OWN = "00000000000000000002";
    private static final String PARTNER_1 = "00000000000000000001";
    private static final String PARTNER_2 = "00000000000000000003";
    private static final String SERVICE = "urn:test:service:signals";
    private static final String ORIGINAL_ID = "orig-out-1";

    @BeforeEach
    void setUp() {
        // De route-cache leeft over tests heen; zonder wissen lekt een gestubde route naar andere tests.
        cacheManager.getCacheNames().forEach(name -> cacheManager.getCache(name).clear());
        messageRepository.deleteAll();
        when(cpaValidationService.validateCpaAndOin(any(), any())).thenReturn(CpaValidationResult.success(
            CpaDto.builder().cpaId(CPA).status("ACTIVE").cpaXml("<cpa/>").build()));
        when(cpaValidationService.getPartnerCertificates(anyString(), anyString())).thenReturn(List.of(
            PartnerCertificateDto.builder().certificatePem("CERT-PEM").certificateUsage("SIGNING").build()));
        messageRepository.save(sentOutbound(ORIGINAL_ID, CPA, PARTNER_1));
    }

    // ═══ 1. ACK omzeilt de inbound-validatie (Ping-spoofing is afgedekt door de ingress) ═══

    @Test
    @DisplayName("(controle) ACK van de juiste partner met kloppende mTLS-OIN -> DELIVERED")
    void ack_fromRecipientWithMatchingOin_isDelivered() throws Exception {
        postSoap(ackXml(ORIGINAL_ID, CPA, PARTNER_1, false), PARTNER_1);

        assertThat(status(ORIGINAL_ID)).isEqualTo(MessageStatus.DELIVERED);
    }

    @Test
    @DisplayName("(gewenst) ACK met mTLS-OIN die niet overeenkomt met eb:From wordt geweigerd; status blijft SENT")
    void ack_withSpoofedClientOin_isRejected() throws Exception {
        postSoap(ackXml(ORIGINAL_ID, CPA, PARTNER_1, false), PARTNER_2);

        assertThat(status(ORIGINAL_ID)).isEqualTo(MessageStatus.SENT);
    }

    @Test
    @DisplayName("(gewenst) ACK zonder X-Forwarded-Client-OIN wordt geweigerd (enforce=true); status blijft SENT")
    void ack_withoutClientOinHeader_isRejected() throws Exception {
        postSoap(ackXml(ORIGINAL_ID, CPA, PARTNER_1, false), null);

        assertThat(status(ORIGINAL_ID)).isEqualTo(MessageStatus.SENT);
    }

    @Test
    @DisplayName("(gewenst) ACK onder een CPA die niet geldig is (niet ACTIVE/onbekend) wordt genegeerd; status blijft SENT")
    void ack_underInvalidCpa_isRejected() throws Exception {
        when(cpaValidationService.validateCpaAndOin(eq(CPA), any()))
            .thenReturn(CpaValidationResult.failure("CPA niet actief"));

        postSoap(ackXml(ORIGINAL_ID, CPA, PARTNER_1, false), PARTNER_1);

        assertThat(status(ORIGINAL_ID)).isEqualTo(MessageStatus.SENT);
    }

    @Test
    @DisplayName("(controle) Ping met kloppende identiteit -> Pong")
    void ping_withMatchingOin_returnsPong() throws Exception {
        HttpResponse<String> response = postSoap(pingXml(PARTNER_1), PARTNER_1);

        assertThat(response.body()).contains("Pong");
    }

    // ═══ 2. ACK/MessageError wordt niet aan de afzender gekoppeld ═════════════

    @Test
    @DisplayName("(gewenst) ACK van een andere partij dan de oorspronkelijke ontvanger verandert de status niet")
    void ack_fromOtherPartyThanOriginalRecipient_isIgnored() throws Exception {
        postSoap(ackXml(ORIGINAL_ID, OTHER_CPA, PARTNER_2, false), PARTNER_2);

        assertThat(status(ORIGINAL_ID)).isEqualTo(MessageStatus.SENT);
    }

    @Test
    @DisplayName("(gewenst) ACK onder een andere CPA dan het oorspronkelijke bericht verandert de status niet")
    void ack_withDifferentCpaId_isIgnored() throws Exception {
        postSoap(ackXml(ORIGINAL_ID, OTHER_CPA, PARTNER_1, false), PARTNER_1);

        assertThat(status(ORIGINAL_ID)).isEqualTo(MessageStatus.SENT);
    }

    @Test
    @DisplayName("(controle) MessageError van de oorspronkelijke ontvanger -> bericht FAILED")
    void messageError_fromRecipient_failsOutbound() throws Exception {
        postSoap(messageErrorXml(ORIGINAL_ID, CPA, PARTNER_1), PARTNER_1);

        assertThat(status(ORIGINAL_ID)).isEqualTo(MessageStatus.FAILED);
    }

    @Test
    @DisplayName("(gewenst) MessageError van een andere partij laat het uitgaande bericht van een ander ongemoeid")
    void messageError_fromOtherParty_isIgnored() throws Exception {
        postSoap(messageErrorXml(ORIGINAL_ID, OTHER_CPA, PARTNER_2), PARTNER_2);

        assertThat(status(ORIGINAL_ID)).isEqualTo(MessageStatus.SENT);
    }

    // ═══ 3. Ondertekende ACK afdwingen ════════════════════════════════════════

    @Test
    @DisplayName("(controle) Ondertekende ACK onder een ondertekend profiel -> DELIVERED")
    void signedAck_whenCpaRequiresSignature_isDelivered() throws Exception {
        cpaRequiresSignedAcks();

        postSoap(ackXml(ORIGINAL_ID, CPA, PARTNER_1, true), PARTNER_1);

        assertThat(status(ORIGINAL_ID)).isEqualTo(MessageStatus.DELIVERED);
    }

    @Test
    @DisplayName("(gewenst) Ongetekende ACK terwijl de CPA ondertekening eist wordt geweigerd; status blijft SENT")
    void unsignedAck_whenCpaRequiresSignature_isRejected() throws Exception {
        cpaRequiresSignedAcks();

        postSoap(ackXml(ORIGINAL_ID, CPA, PARTNER_1, false), PARTNER_1);

        assertThat(status(ORIGINAL_ID)).isEqualTo(MessageStatus.SENT);
    }

    // ═══ 8. Verouderde route-cache ════════════════════════════════════════════

    @Test
    @Disabled("Open bevinding: outbound-route/-channel cache heeft TTL 300 s (spring.cache.caffeine.spec); "
        + "bewust niet aangepast, apart oppakken")
    @DisplayName("(gewenst) Na verwijderen van de CPA-route wordt een nieuw bericht binnen 10 s geweigerd (TTL of eviction)")
    void removedCpaRoute_isNoLongerAcceptedWithinSeconds() throws Exception {
        String service = "urn:test:service:cache-staleness";
        orchestratorService.processInboundMessage(
            parse(businessXml("cache-1", service)), businessHeader("cache-1", service), "<raw/>", PARTNER_1);

        when(cpaValidationService.getOutboundRoute(eq(CPA), any(), any(), eq(service), any(), any(), any(), any()))
            .thenThrow(new EbmsException("ROUTE_NOT_FOUND", "route verwijderd uit CPA"));

        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(500))
            .untilAsserted(() -> {
                String id = "cache-" + System.nanoTime();
                try {
                    orchestratorService.processInboundMessage(
                        parse(businessXml(id, service)), businessHeader(id, service), "<raw/>", PARTNER_1);
                    throw new AssertionError("verwijderde route wordt nog geaccepteerd");
                } catch (EbmsException expected) {
                    assertThat(expected.getErrorCode()).isEqualTo("ValueNotRecognized");
                }
            });
    }

    // ═══ Helpers ══════════════════════════════════════════════════════════════

    private void cpaRequiresSignedAcks() {
        when(cpaValidationService.getOutboundRoute(eq(CPA), eq(OWN), eq(PARTNER_1), any(), any(), any(), any(), any()))
            .thenReturn(OutboundRouteDto.builder().cpaId(CPA).signatureRequired(true).build());
        when(cpaValidationService.getDeliveryChannel(CPA, PARTNER_1))
            .thenReturn(DeliveryChannelDto.builder().cpaId(CPA).partyId(PARTNER_1).dkProfile("osb-rm-s").build());
    }

    private MessageStatus status(String messageId) {
        return messageRepository.findByMessageIdAndDirection(messageId, MessageDirection.OUTBOUND)
            .orElseThrow().getStatus();
    }

    private EbmsMessageEntity sentOutbound(String messageId, String cpaId, String toParty) {
        return EbmsMessageEntity.builder()
            .messageId(messageId).conversationId("conv-" + messageId).cpaId(cpaId)
            .fromPartyId(OWN).toPartyId(toParty).service(SERVICE).action("TestAction")
            .direction(MessageDirection.OUTBOUND).status(MessageStatus.SENT)
            .ackRequested(true).timestamp(Instant.now())
            .rawSoapXml("<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body/></soap:Envelope>")
            .build();
    }

    private String ackXml(String refToMessageId, String cpaId, String ackSender, boolean signed) throws Exception {
        EbxmlMessageHeader original = EbxmlMessageHeader.builder()
            .cpaId(cpaId).conversationId("conv-" + refToMessageId)
            .from(List.of(PartyId.builder().value(OWN).build()))
            .to(List.of(PartyId.builder().value(ackSender).build()))
            .messageInfo(MessageInfo.builder().messageId(refToMessageId).build())
            .build();
        SOAPMessage ack = soapHelper.createAck(original);
        if (signed) {
            ack.getSOAPHeader().addChildElement("Signature", "ds", "http://www.w3.org/2000/09/xmldsig#");
        }
        ack.saveChanges();
        return soapHelper.soapToString(ack);
    }

    private String messageErrorXml(String refToMessageId, String cpaId, String sender) throws Exception {
        EbxmlMessageHeader header = systemHeader("msgerr-" + sender, cpaId, sender, "MessageError");
        SOAPMessage message = soapHelper.buildOutboundSoap(header, false);
        SOAPElement messageData = (SOAPElement) message.getSOAPHeader()
            .getElementsByTagNameNS(SoapHelper.EBXML_MSG_NS, "MessageData").item(0);
        messageData.addChildElement("RefToMessageId", "eb", SoapHelper.EBXML_MSG_NS).addTextNode(refToMessageId);
        message.saveChanges();
        return soapHelper.soapToString(message);
    }

    private String pingXml(String sender) {
        return soapHelper.soapToString(soapHelper.buildOutboundSoap(
            systemHeader("ping-" + sender, CPA, sender, "Ping"), false));
    }

    private EbxmlMessageHeader systemHeader(String messageId, String cpaId, String sender, String action) {
        return EbxmlMessageHeader.builder()
            .cpaId(cpaId).conversationId("conv-" + messageId)
            .from(List.of(PartyId.builder().value(sender).build()))
            .to(List.of(PartyId.builder().value(OWN).build()))
            .service(ServiceType.builder().value(SoapHelper.EBXML_PING_SERVICE).build())
            .action(action)
            .messageInfo(MessageInfo.builder().messageId(messageId).timestamp(Instant.now()).build())
            .build();
    }

    private EbxmlMessageHeader businessHeader(String messageId, String service) {
        return EbxmlMessageHeader.builder()
            .cpaId(CPA).conversationId("conv-" + messageId)
            .from(List.of(PartyId.builder().value(PARTNER_1).build()))
            .to(List.of(PartyId.builder().value(OWN).build()))
            .service(ServiceType.builder().value(service).build())
            .action("TestAction")
            .messageInfo(MessageInfo.builder().messageId(messageId).timestamp(Instant.now()).build())
            .build();
    }

    private String businessXml(String messageId, String service) {
        return soapHelper.soapToString(soapHelper.buildOutboundSoap(businessHeader(messageId, service), false));
    }

    private SOAPMessage parse(String xml) {
        return soapHelper.soapFromString(xml);
    }

    private HttpResponse<String> postSoap(String xml, String clientOin) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/services/ebms"))
            .header("Content-Type", "text/xml; charset=UTF-8")
            .header("SOAPAction", "\"ebXML\"")
            .POST(HttpRequest.BodyPublishers.ofString(xml));
        if (clientOin != null) {
            request.header("X-Forwarded-Client-OIN", clientOin);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
