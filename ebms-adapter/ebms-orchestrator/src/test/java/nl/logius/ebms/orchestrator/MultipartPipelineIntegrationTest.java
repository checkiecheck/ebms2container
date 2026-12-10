package nl.logius.ebms.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.xml.soap.SOAPMessage;
import nl.logius.ebms.common.model.amqp.EbmsInboundMessage;
import nl.logius.ebms.common.model.amqp.EbmsOutboundMessage;
import nl.logius.ebms.common.model.amqp.PayloadAttachment;
import nl.logius.ebms.common.model.cpa.CpaDto;
import nl.logius.ebms.common.model.cpa.DeliveryChannelDto;
import nl.logius.ebms.common.model.cpa.OutboundRouteDto;
import nl.logius.ebms.common.model.ebxml.EbxmlMessageHeader;
import nl.logius.ebms.common.model.ebxml.MessageInfo;
import nl.logius.ebms.common.model.ebxml.PartyId;
import nl.logius.ebms.common.model.ebxml.ServiceType;
import nl.logius.ebms.orchestrator.config.RabbitMqConfig;
import nl.logius.ebms.orchestrator.entity.EbmsMessageEntity;
import nl.logius.ebms.orchestrator.entity.MessageDirection;
import nl.logius.ebms.orchestrator.entity.MessageStatus;
import nl.logius.ebms.orchestrator.mime.MimePart;
import nl.logius.ebms.orchestrator.mime.MultipartRelated;
import nl.logius.ebms.orchestrator.repository.EbmsMessageRepository;
import nl.logius.ebms.orchestrator.service.AttachmentService;
import nl.logius.ebms.orchestrator.service.CpaValidationResult;
import nl.logius.ebms.orchestrator.service.CpaValidationService;
import nl.logius.ebms.orchestrator.service.CryptoServiceClient;
import nl.logius.ebms.orchestrator.service.InboundQueueRegistry;
import nl.logius.ebms.orchestrator.soap.SoapHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Multipart (ebMS2 SOAP with Attachments) end-to-end: uitgaand naar een echte HTTP-partner en
 * inkomend via het CXF-endpoint, tegen echte PostgreSQL en RabbitMQ.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class MultipartPipelineIntegrationTest {

    private static final Path STORE = createStore();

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
        registry.add("ebms.payload.store-path", STORE::toString);
    }

    @MockitoBean
    CpaValidationService cpaValidationService;

    @MockitoBean
    CryptoServiceClient cryptoServiceClient;

    @Autowired
    EbmsMessageRepository messageRepository;

    @Autowired
    AttachmentService attachmentService;

    @Autowired
    RabbitTemplate rabbitTemplate;

    @Autowired
    org.springframework.amqp.core.AmqpAdmin amqpAdmin;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    SoapHelper soapHelper;

    @LocalServerPort
    int port;

    private static final String CPA = "urn:test:cpa:multipart";
    private static final String OWN = "00000000000000000002";
    private static final String PARTNER = "00000000000000000001";

    private HttpServer partner;
    private final AtomicReference<String> partnerContentType = new AtomicReference<>();
    private final AtomicReference<byte[]> partnerBody = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        messageRepository.deleteAll();
        when(cpaValidationService.validateCpaAndOin(any(), any())).thenReturn(CpaValidationResult.success(
            CpaDto.builder().cpaId(CPA).status("ACTIVE").cpaXml("<cpa/>").build()));

        partner = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        partner.createContext("/ebms", exchange -> {
            partnerContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            partnerBody.set(exchange.getRequestBody().readAllBytes());
            exchange.sendResponseHeaders(204, -1);
        });
        partner.start();
    }

    @AfterEach
    void tearDown() {
        partner.stop(0);
    }

    // ═══ Uitgaand ═════════════════════════════════════════════════════════════

    @Test
    @DisplayName("Uitgaand: PDF uit de payload-store komt als multipart/related met Manifest en identieke bytes bij de partner")
    void outbound_pdfArrivesAsMultipartWithIdenticalBytes() throws Exception {
        String service = "urn:test:service:out-ok";
        stubOutboundRoute(service, "osb-be", false);
        byte[] pdf = randomBytes(3 * 1024 * 1024, 11);
        Files.createDirectories(STORE.resolve("out"));
        Files.write(STORE.resolve("out/test.pdf"), pdf);

        publishOutbound("mp-out-1", service, List.of(
            PayloadAttachment.builder().contentType("application/pdf").ref("out/test.pdf").build()));

        awaitOutboundStatus("mp-out-1", MessageStatus.DELIVERED);

        assertThat(partnerContentType.get()).startsWith("multipart/related");
        MultipartRelated.Parsed parsed = MultipartRelated.parse(partnerBody.get(), partnerContentType.get());
        assertThat(parsed.attachments()).singleElement().satisfies(part -> {
            assertThat(part.contentType()).isEqualTo("application/pdf");
            assertThat(part.content()).isEqualTo(pdf);
        });
        String contentId = parsed.attachments().get(0).contentId();
        SOAPMessage envelope = soapHelper.soapFromString(parsed.root().text());
        assertThat(soapHelper.parseManifestContentIds(envelope)).containsExactly(contentId);
        assertThat(soapHelper.parseMessageHeader(envelope.getSOAPHeader()).getMessageInfo().getMessageId())
            .isEqualTo("mp-out-1");
        assertThat(new String(partnerBody.get(), StandardCharsets.ISO_8859_1).toLowerCase())
            .doesNotContain("content-transfer-encoding");

        List<PayloadAttachment> registered = attachmentService.find("mp-out-1");
        assertThat(registered).singleElement().satisfies(a -> {
            assertThat(a.getContentId()).isEqualTo(contentId);
            assertThat(a.getSize()).isEqualTo(pdf.length);
            assertThat(a.getSha256()).isEqualTo(sha256(pdf));
        });
    }

    @Test
    @DisplayName("Uitgaand: bijlage bij een ondertekend profiel gaat mee; crypto-service krijgt alleen de digest per Content-ID")
    @SuppressWarnings("unchecked")
    void outbound_attachmentWithSignedProfile_signsWithAttachmentDigest() throws Exception {
        String service = "urn:test:service:out-signed";
        stubOutboundRoute(service, "osb-be-s", true);
        byte[] pdf = {1, 2, 3};
        Files.createDirectories(STORE.resolve("out"));
        Files.write(STORE.resolve("out/signed.pdf"), pdf);
        when(cryptoServiceClient.sign(anyString(), anyString(), anyString(), any(), any(), anyMap()))
            .thenAnswer(invocation -> invocation.getArgument(0));

        publishOutbound("mp-out-signed", service, List.of(
            PayloadAttachment.builder().contentType("application/pdf").ref("out/signed.pdf").build()));

        awaitOutboundStatus("mp-out-signed", MessageStatus.DELIVERED);
        ArgumentCaptor<Map<String, String>> digests = ArgumentCaptor.forClass(Map.class);
        verify(cryptoServiceClient).sign(anyString(), anyString(), eq("mp-out-signed"), any(), any(), digests.capture());
        String contentId = attachmentService.find("mp-out-signed").get(0).getContentId();
        assertThat(digests.getValue()).containsOnlyKeys(contentId);
        assertThat(digests.getValue().get(contentId)).isEqualTo(
            Base64.getEncoder().encodeToString(HexFormat.of().parseHex(sha256(pdf))));
        assertThat(MultipartRelated.parse(partnerBody.get(), partnerContentType.get()).attachments())
            .singleElement().satisfies(part -> assertThat(part.content()).isEqualTo(pdf));
    }

    @Test
    @DisplayName("Uitgaand: bijlage bij een versleuteld profiel wordt geweigerd; er wordt niets verstuurd")
    void outbound_attachmentWithEncryptedProfile_isRefusedWithoutSending() throws Exception {
        String service = "urn:test:service:out-encrypted";
        stubOutboundRoute(service, "osb-be-e", false);
        Files.createDirectories(STORE.resolve("out"));
        Files.write(STORE.resolve("out/enc.pdf"), new byte[] {1, 2, 3});

        publishOutbound("mp-out-enc", service, List.of(
            PayloadAttachment.builder().contentType("application/pdf").ref("out/enc.pdf").build()));

        awaitOutboundStatus("mp-out-enc", MessageStatus.FAILED);
        assertThat(outbound("mp-out-enc").getErrorMessage()).contains("ATTACHMENTS_NOT_SUPPORTED");
        assertThat(partnerBody.get()).isNull();
    }

    @Test
    @DisplayName("Uitgaand: bestandsnaam uit de BO wordt bewaard; zonder naam wordt <bestandsnaam> uit de XML afgeleid")
    void outbound_fileNameIsDeclaredOrDerivedFromPayload() throws Exception {
        String service = "urn:test:service:out-names";
        stubOutboundRoute(service, "osb-be", false);
        Files.createDirectories(STORE.resolve("out"));
        Files.write(STORE.resolve("out/a.bin"), new byte[] {1, 2, 3});
        Files.writeString(STORE.resolve("out/aflever.xml"),
            "<afleverRequest><berichtInhoud><bestandsnaam>18014093-2026.xbrl</bestandsnaam></berichtInhoud></afleverRequest>");

        publishOutbound("mp-out-names", service, List.of(
            PayloadAttachment.builder().contentType("application/octet-stream").ref("out/a.bin")
                .fileName("../mijn rapport.pdf").build(),
            PayloadAttachment.builder().contentType("text/xml; charset=UTF-8").ref("out/aflever.xml").build()));

        awaitOutboundStatus("mp-out-names", MessageStatus.DELIVERED);
        assertThat(attachmentService.find("mp-out-names")).extracting(PayloadAttachment::getFileName)
            .containsExactly("mijn rapport.pdf", "18014093-2026.xbrl");
    }

    @Test
    @DisplayName("Uitgaand: ontbrekende of gemanipuleerde payload geeft FAILED met duidelijke code, niets verstuurd")
    void outbound_missingOrTamperedPayload_failsWithoutSending() throws Exception {
        String service = "urn:test:service:out-bad";
        stubOutboundRoute(service, "osb-be", false);
        Files.createDirectories(STORE.resolve("out"));
        Files.write(STORE.resolve("out/real.pdf"), new byte[] {1, 2, 3});

        publishOutbound("mp-out-missing", service, List.of(
            PayloadAttachment.builder().contentType("application/pdf").ref("out/bestaat-niet.pdf").build()));
        publishOutbound("mp-out-tampered", service, List.of(
            PayloadAttachment.builder().contentType("application/pdf").ref("out/real.pdf")
                .sha256("0".repeat(64)).build()));
        publishOutbound("mp-out-traversal", service, List.of(
            PayloadAttachment.builder().contentType("application/pdf").ref("../etc/passwd").build()));

        awaitOutboundStatus("mp-out-missing", MessageStatus.FAILED);
        awaitOutboundStatus("mp-out-tampered", MessageStatus.FAILED);
        awaitOutboundStatus("mp-out-traversal", MessageStatus.FAILED);
        assertThat(outbound("mp-out-missing").getErrorMessage()).contains("PAYLOAD_NOT_FOUND");
        assertThat(outbound("mp-out-tampered").getErrorMessage()).contains("PAYLOAD_INTEGRITY");
        assertThat(outbound("mp-out-traversal").getErrorMessage()).contains("PAYLOAD_NOT_FOUND");
        assertThat(partnerBody.get()).isNull();
    }

    // ═══ Inkomend ═════════════════════════════════════════════════════════════

    @Test
    @DisplayName("Inkomend: multipart via HTTP -> bijlage in de payload-store, metadata op de service-queue, root-XML ongewijzigd")
    void inbound_multipartIsStoredAndPublishedWithMetadata() throws Exception {
        String service = "urn:test:service:in-ok";
        byte[] pdf = randomBytes(3 * 1024 * 1024, 5);
        String cid = "pdf-1@partner.example";
        String envelope = envelope("mp-in-1", service, List.of(cid), false);

        HttpResponse<String> response = post(MultipartRelated.write(envelope, "root@partner.example",
            List.of(new MimePart(cid, "application/pdf", pdf))), PARTNER);

        assertThat(response.statusCode()).isEqualTo(200);
        Message queued = rabbitTemplate.receive(InboundQueueRegistry.queueName(service), 10_000);
        assertThat(queued).isNotNull();
        EbmsInboundMessage inbound = objectMapper.readValue(queued.getBody(), EbmsInboundMessage.class);
        assertThat(inbound.getRawSoapXml()).isEqualTo(envelope);
        assertThat(inbound.getAttachments()).singleElement().satisfies(a -> {
            assertThat(a.getContentId()).isEqualTo(cid);
            assertThat(a.getContentType()).isEqualTo("application/pdf");
            assertThat(a.getSize()).isEqualTo(pdf.length);
            assertThat(a.getSha256()).isEqualTo(sha256(pdf));
            try {
                assertThat(Files.readAllBytes(STORE.resolve(a.getRef()))).isEqualTo(pdf);
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });
        assertThat(messageRepository.findByMessageIdAndDirection("mp-in-1", MessageDirection.INBOUND)
            .orElseThrow().getStatus()).isEqualTo(MessageStatus.DELIVERED);
        assertThat(attachmentService.find("mp-in-1")).hasSize(1);
    }

    @Test
    @DisplayName("Inkomend: <bestandsnaam> uit de XML wordt bewaard en is via de admin-API op te vragen; zonder naam blijft het veld leeg")
    void inbound_fileNameIsStoredAndExposedViaAdminApi() throws Exception {
        String service = "urn:test:service:in-names";
        String cidXml = "aflever@partner.example";
        String cidPdf = "pdf@partner.example";
        byte[] aflever = ("<afleverRequest><berichtInhoud><bestandsnaam>18014093-2026.xbrl</bestandsnaam>"
            + "<inhoud>AAAA</inhoud></berichtInhoud></afleverRequest>").getBytes(StandardCharsets.UTF_8);
        String envelope = envelope("mp-in-names", service, List.of(cidXml, cidPdf), false);

        HttpResponse<String> response = post(MultipartRelated.write(envelope, "root@partner.example", List.of(
            new MimePart(cidXml, "text/xml; charset=UTF-8", aflever),
            new MimePart(cidPdf, "application/pdf", new byte[] {1, 2}))), PARTNER);

        assertThat(response.statusCode()).isEqualTo(200);
        Message queued = rabbitTemplate.receive(InboundQueueRegistry.queueName(service), 10_000);
        assertThat(queued).isNotNull();
        assertThat(attachmentService.find("mp-in-names")).extracting(PayloadAttachment::getFileName)
            .containsExactly("18014093-2026.xbrl", null);
        HttpResponse<String> api = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
            URI.create("http://localhost:" + port + "/api/admin/messages/mp-in-names/attachments")).build(),
            HttpResponse.BodyHandlers.ofString());
        assertThat(api.statusCode()).isEqualTo(200);
        assertThat(api.body()).contains("18014093-2026.xbrl");

        // De berichtenlijst bevat aantal en namen, zonder per bericht een extra query
        HttpResponse<String> list = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
            URI.create("http://localhost:" + port + "/api/admin/messages?direction=INBOUND&size=200")).build(),
            HttpResponse.BodyHandlers.ofString());
        com.fasterxml.jackson.databind.JsonNode row = null;
        for (com.fasterxml.jackson.databind.JsonNode node : objectMapper.readTree(list.body()).get("content")) {
            if ("mp-in-names".equals(node.get("messageId").asText())) {
                row = node;
            }
        }
        assertThat(row).isNotNull();
        assertThat(row.get("attachmentCount").asInt()).isEqualTo(2);
        assertThat(row.get("attachmentFileNames")).hasSize(1);
        assertThat(row.get("attachmentFileNames").get(0).asText()).isEqualTo("18014093-2026.xbrl");
    }

    @Test
    @DisplayName("Inkomend: manifest verwijst naar een deel dat ontbreekt -> MimeProblem, FAILED, niet gequeued")
    void inbound_unresolvableCid_isRejected() throws Exception {
        String service = "urn:test:service:in-missing-part";
        String envelope = envelope("mp-in-missing", service, List.of("niet-aanwezig@x"), false);

        HttpResponse<String> response = post(MultipartRelated.write(envelope, "root@x", List.of()), PARTNER);

        assertRejected(response, "mp-in-missing", "MimeProblem", service);
    }

    @Test
    @DisplayName("Inkomend: MIME-deel zonder verwijzing in het manifest -> MimeProblem")
    void inbound_partWithoutManifestReference_isRejected() throws Exception {
        String service = "urn:test:service:in-extra-part";
        String envelope = envelope("mp-in-extra", service, List.of(), false);

        HttpResponse<String> response = post(MultipartRelated.write(envelope, "root@x",
            List.of(new MimePart("los@x", "application/pdf", new byte[] {1}))), PARTNER);

        assertRejected(response, "mp-in-extra", "MimeProblem", service);
    }

    @Test
    @DisplayName("Inkomend: bijlage bij een ondertekend bericht -> NotSupported (geen stille downgrade)")
    void inbound_attachmentWithSignature_isRejected() throws Exception {
        String service = "urn:test:service:in-signed";
        String envelope = envelope("mp-in-signed", service, List.of("a@x"), true);

        HttpResponse<String> response = post(MultipartRelated.write(envelope, "root@x",
            List.of(new MimePart("a@x", "application/pdf", new byte[] {1}))), PARTNER);

        assertRejected(response, "mp-in-signed", "NotSupported", service);
    }

    // ═══ Helpers ══════════════════════════════════════════════════════════════

    private void assertRejected(HttpResponse<String> response, String messageId, String code, String service) {
        assertThat(response.body()).contains(code);
        EbmsMessageEntity entity = messageRepository.findByMessageIdAndDirection(messageId, MessageDirection.INBOUND)
            .orElseThrow();
        assertThat(entity.getStatus()).isEqualTo(MessageStatus.FAILED);
        assertThat(entity.getErrorMessage()).contains(code);
        assertThat(amqpAdmin.getQueueProperties(InboundQueueRegistry.queueName(service))).isNull();
    }

    private String envelope(String messageId, String service, List<String> cids, boolean signed) throws Exception {
        EbxmlMessageHeader header = EbxmlMessageHeader.builder()
            .cpaId(CPA).conversationId("conv-" + messageId)
            .from(List.of(PartyId.builder().value(PARTNER).build()))
            .to(List.of(PartyId.builder().value(OWN).build()))
            .service(ServiceType.builder().value(service).build()).action("Send")
            .messageInfo(MessageInfo.builder().messageId(messageId).timestamp(Instant.now()).build())
            .build();
        SOAPMessage message = soapHelper.buildOutboundSoap(header, false, cids);
        if (signed) {
            message.getSOAPHeader().addChildElement("Signature", "ds", "http://www.w3.org/2000/09/xmldsig#");
            message.saveChanges();
        }
        return soapHelper.soapToString(message);
    }

    private HttpResponse<String> post(MultipartRelated.Package pkg, String clientOin) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/services/ebms"))
            .header("Content-Type", pkg.contentType())
            .header("SOAPAction", "\"ebXML\"")
            .header("X-Forwarded-Client-OIN", clientOin)
            .POST(HttpRequest.BodyPublishers.ofByteArray(pkg.body()))
            .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void stubOutboundRoute(String service, String profile, boolean signatureRequired) {
        when(cpaValidationService.getOutboundRoute(eq(CPA), eq(OWN), eq(PARTNER), eq(service), any(), eq("Send"),
                any(), any()))
            .thenReturn(OutboundRouteDto.builder().cpaId(CPA).fromPartyId(OWN).toPartyId(PARTNER)
                .service(service).action("Send").fromRole("Sender").toRole("Receiver")
                .signatureRequired(signatureRequired)
                .channel(DeliveryChannelDto.builder().cpaId(CPA).partyId(PARTNER).channelId("ch").dkProfile(profile)
                    .endpointUrl("http://localhost:" + partner.getAddress().getPort() + "/ebms")
                    .persistDuration(86_400).build())
                .build());
    }

    private void publishOutbound(String messageId, String service, List<PayloadAttachment> attachments) {
        EbxmlMessageHeader header = EbxmlMessageHeader.builder()
            .cpaId(CPA).conversationId("conv-" + messageId)
            .from(List.of(PartyId.builder().value(OWN).build()))
            .to(List.of(PartyId.builder().value(PARTNER).build()))
            .service(ServiceType.builder().value(service).build()).action("Send")
            .messageInfo(MessageInfo.builder().messageId(messageId).timestamp(Instant.now()).build())
            .build();
        rabbitTemplate.convertAndSend(RabbitMqConfig.EXCHANGE_EBMS, RabbitMqConfig.ROUTING_OUTBOUND,
            EbmsOutboundMessage.builder().messageId(messageId).header(header).attachments(attachments).build());
    }

    private EbmsMessageEntity outbound(String messageId) {
        return messageRepository.findByMessageIdAndDirection(messageId, MessageDirection.OUTBOUND).orElseThrow();
    }

    private void awaitOutboundStatus(String messageId, MessageStatus expected) {
        await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(250)).untilAsserted(() ->
            assertThat(messageRepository.findByMessageIdAndDirection(messageId, MessageDirection.OUTBOUND)
                .orElseThrow(() -> new AssertionError("nog niet gepersisteerd: " + messageId)).getStatus())
                .isEqualTo(expected));
    }

    private static byte[] randomBytes(int size, long seed) {
        byte[] bytes = new byte[size];
        new Random(seed).nextBytes(bytes);
        return bytes;
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static Path createStore() {
        try {
            return Files.createTempDirectory("ebms-payload-it");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
