package nl.logius.ebms.cpa.service;

import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.common.model.cpa.OutboundRouteDto;
import nl.logius.ebms.cpa.entity.CpaDeliveryChannelEntity;
import nl.logius.ebms.cpa.entity.CpaOutboundRouteEntity;
import nl.logius.ebms.cpa.mapper.CpaMapper;
import nl.logius.ebms.cpa.repository.CpaDeliveryChannelRepository;
import nl.logius.ebms.cpa.repository.CpaOutboundRouteRepository;
import nl.logius.ebms.cpa.repository.CpaPartyRepository;
import nl.logius.ebms.cpa.repository.CpaRepository;
import nl.logius.ebms.cpa.repository.PartnerCertificateRepository;
import nl.logius.ebms.cpa.util.CpaPartyXmlParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** CPA-lookup voor CPA-BULT-ILENT-MAIN-001 in beide richtingen: echte parser en mapper, in-memory repositories. */
class CpaBultIlentLookupTest {

    private static final String CPA_ID = "CPA-BULT-ILENT-MAIN-001";
    private static final String BULT = "00000000000101010101";
    private static final String ILT = "00000001851407742000";
    private static final String BULT_ENDPOINT = "https://bult.bz:8844/services/ebms";
    private static final String ILT_ENDPOINT = "https://api-acc.resources.ilent.nl/ebms/v2";
    private static final String EBMS_SERVICE = "urn:oasis:names:tc:ebxml-msg:service";
    private static final String TEST_SERVICE = "http://test.ilent.nl/services/TestService";
    private static final String SHA256 = "http://www.w3.org/2001/04/xmlenc#sha256";
    private static final String RSA_SHA256 = "http://www.w3.org/2001/04/xmldsig-more#rsa-sha256";

    private CpaService cpaService;

    @BeforeEach
    void setUp() throws IOException {
        String xml = new String(getClass().getResourceAsStream("/cpa/CPA-BULT-ILENT-MAIN-001.xml")
            .readAllBytes(), StandardCharsets.UTF_8);
        CpaPartyXmlParser parser = new CpaPartyXmlParser();
        List<CpaOutboundRouteEntity> routes = parser.parseOutboundRoutes(xml, CPA_ID);
        List<CpaDeliveryChannelEntity> channels = parser.parseDeliveryChannels(xml, CPA_ID);

        CpaOutboundRouteRepository routeRepository = mock(CpaOutboundRouteRepository.class);
        when(routeRepository.findByCpaIdAndFromPartyIdAndToPartyId(anyString(), anyString(), anyString()))
            .thenAnswer(call -> routes.stream()
                .filter(r -> r.getFromPartyId().equals(call.getArgument(1))
                    && r.getToPartyId().equals(call.getArgument(2)))
                .toList());
        when(routeRepository.findByCpaId(CPA_ID)).thenReturn(routes);

        CpaDeliveryChannelRepository channelRepository = mock(CpaDeliveryChannelRepository.class);
        when(channelRepository.findByCpaIdAndPartyIdAndChannelId(anyString(), anyString(), anyString()))
            .thenAnswer(call -> channels.stream()
                .filter(c -> c.getPartyId().equals(call.getArgument(1))
                    && c.getChannelId().equals(call.getArgument(2)))
                .findFirst());

        cpaService = new CpaService(mock(CpaRepository.class), mock(CpaPartyRepository.class),
            channelRepository, routeRepository, mock(PartnerCertificateRepository.class),
            Mappers.getMapper(CpaMapper.class), parser);
    }

    @Test
    void parsesSixOutboundRoutesPerDirection() {
        List<CpaOutboundRouteEntity> routes = new CpaPartyXmlParser().parseOutboundRoutes(cpaXml(), CPA_ID);

        assertThat(routes).hasSize(12);
        assertThat(routes).filteredOn(r -> r.getFromPartyId().equals(BULT)).hasSize(6);
        assertThat(routes).filteredOn(r -> r.getFromPartyId().equals(ILT)).hasSize(6);
    }

    // ── Bult → ILT ──────────────────────────────────────────────────────

    @Test
    void bultToIlt_ping_isUnsignedBestEffort() {
        OutboundRouteDto route = lookup(BULT, ILT, EBMS_SERVICE, "Ping");

        assertThat(route.getChannel().getChannelId()).isEqualTo("ch-ilt-unsigned-noack");
        assertThat(route.getChannel().getEndpointUrl()).isEqualTo(ILT_ENDPOINT);
        assertThat(route.getChannel().getDkProfile()).isEqualTo("osb-be");
        assertThat(route.isSignatureRequired()).isFalse();
        assertThat(route.getFromRole()).isEqualTo("Initiator");
        assertThat(route.getToRole()).isEqualTo("Responder");
    }

    @Test
    void bultToIlt_pong_isUnsignedBestEffort() {
        OutboundRouteDto route = lookup(BULT, ILT, EBMS_SERVICE, "Pong");

        assertThat(route.getChannel().getChannelId()).isEqualTo("ch-ilt-unsigned-noack");
        assertThat(route.getChannel().getEndpointUrl()).isEqualTo(ILT_ENDPOINT);
        assertThat(route.getFromRole()).isEqualTo("Responder");
        assertThat(route.getToRole()).isEqualTo("Initiator");
    }

    @ParameterizedTest
    @ValueSource(strings = {"unsigned-noack", "unsigned-ack", "signed-noack", "signed-ack"})
    void bultToIlt_testService_usesIltChannelWithMatchingProfile(String variant) {
        OutboundRouteDto route = lookup(BULT, ILT, TEST_SERVICE, actionFor(variant));

        assertTestServiceRoute(route, variant, "ilt", ILT_ENDPOINT);
    }

    // ── ILT → Bult ──────────────────────────────────────────────────────

    @Test
    void iltToBult_ping_isUnsignedBestEffort() {
        OutboundRouteDto route = lookup(ILT, BULT, EBMS_SERVICE, "Ping");

        assertThat(route.getChannel().getChannelId()).isEqualTo("ch-bult-unsigned-noack");
        assertThat(route.getChannel().getEndpointUrl()).isEqualTo(BULT_ENDPOINT);
        assertThat(route.getChannel().getDkProfile()).isEqualTo("osb-be");
        assertThat(route.isSignatureRequired()).isFalse();
        assertThat(route.getFromRole()).isEqualTo("Initiator");
        assertThat(route.getToRole()).isEqualTo("Responder");
    }

    @Test
    void iltToBult_pong_goesBackToBultEndpoint() {
        OutboundRouteDto route = lookup(ILT, BULT, EBMS_SERVICE, "Pong");

        assertThat(route.getChannel().getChannelId()).isEqualTo("ch-bult-unsigned-noack");
        assertThat(route.getChannel().getEndpointUrl()).isEqualTo(BULT_ENDPOINT);
        assertThat(route.getFromRole()).isEqualTo("Responder");
        assertThat(route.getToRole()).isEqualTo("Initiator");
    }

    @ParameterizedTest
    @ValueSource(strings = {"unsigned-noack", "unsigned-ack", "signed-noack", "signed-ack"})
    void iltToBult_testService_usesBultChannelWithMatchingProfile(String variant) {
        OutboundRouteDto route = lookup(ILT, BULT, TEST_SERVICE, actionFor(variant));

        assertTestServiceRoute(route, variant, "bult", BULT_ENDPOINT);
    }

    // ── Negatieve gevallen ──────────────────────────────────────────────

    @Test
    void unknownAction_hasNoRoute() {
        assertThatThrownBy(() -> lookup(ILT, BULT, TEST_SERVICE, "DoesNotExist"))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("ROUTE_NOT_FOUND"));
    }

    @Test
    void serviceTypeMustMatchCpa_noTypeInMessageFindsNoRoute() {
        assertThatThrownBy(() -> cpaService.findOutboundRoute(
            CPA_ID, BULT, ILT, EBMS_SERVICE, null, "Ping", null, null))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("ROUTE_NOT_FOUND"));
    }

    // ── Hulpmethoden ────────────────────────────────────────────────────

    private void assertTestServiceRoute(OutboundRouteDto route, String variant, String receiver, String endpoint) {
        boolean signed = variant.startsWith("signed");
        boolean ack = variant.endsWith("-ack");

        assertThat(route.getChannel().getChannelId()).isEqualTo("ch-" + receiver + "-" + variant);
        assertThat(route.getChannel().getEndpointUrl()).isEqualTo(endpoint);
        assertThat(route.getChannel().getDkProfile())
            .isEqualTo("osb-" + (ack ? "rm" : "be") + (signed ? "-s" : ""));
        assertThat(route.isSignatureRequired()).isEqualTo(signed);
        if (signed) {
            assertThat(route.getHashFunction()).isEqualTo(SHA256);
            assertThat(route.getSignatureAlgorithm()).isEqualTo(RSA_SHA256);
        }
        if (ack) {
            assertThat(route.getChannel().getRetryCount()).isEqualTo(3);
            assertThat(route.getChannel().getRetryInterval()).isEqualTo(60);
        }
        assertThat(route.getFromRole()).isEqualTo("Initiator");
        assertThat(route.getToRole()).isEqualTo("Responder");
    }

    private static String actionFor(String variant) {
        return switch (variant) {
            case "unsigned-noack" -> "TestUnsignedNoAck";
            case "unsigned-ack" -> "TestUnsignedWithAck";
            case "signed-noack" -> "TestSignedNoAck";
            default -> "TestSignedWithAck";
        };
    }

    private OutboundRouteDto lookup(String from, String to, String service, String action) {
        return cpaService.findOutboundRoute(CPA_ID, from, to, service, "string", action, null, null);
    }

    private String cpaXml() {
        try {
            return new String(getClass().getResourceAsStream("/cpa/CPA-BULT-ILENT-MAIN-001.xml")
                .readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
