package nl.logius.ebms.orchestrator.service;

import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.common.model.amqp.EbmsInboundMessage;
import nl.logius.ebms.common.model.cpa.OutboundRouteDto;
import nl.logius.ebms.common.model.ebxml.EbxmlMessageHeader;
import nl.logius.ebms.common.model.ebxml.MessageInfo;
import nl.logius.ebms.common.model.ebxml.PartyId;
import nl.logius.ebms.common.model.ebxml.ServiceType;
import nl.logius.ebms.orchestrator.dto.OwnIdentitiesResponse;
import nl.logius.ebms.orchestrator.soap.SoapHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.core.MessageProperties;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InboundRoutingServiceTest {

    private static final String CPA_ID = "cpa-1";
    private static final String PARTNER = "00000000000000000001";
    private static final String OWN = "00000000000000000002";
    private static final String SERVICE = "urn:osb:service:zaak";

    private final InboundQueueRegistry queueRegistry = mock(InboundQueueRegistry.class);
    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final OwnIdentityService ownIdentityService = mock(OwnIdentityService.class);
    private final CpaChannelCacheService cpaChannelCacheService = mock(CpaChannelCacheService.class);
    private InboundRoutingService service;

    @BeforeEach
    void setUp() {
        service = new InboundRoutingService(
            queueRegistry, rabbitTemplate, ownIdentityService, cpaChannelCacheService);
        when(ownIdentityService.getIdentities()).thenReturn(new OwnIdentitiesResponse(
            List.of(new OwnIdentitiesResponse.Identity(OWN, "CN=own", Instant.now(), Instant.now())), 0));
        when(cpaChannelCacheService.getOutboundRoute(anyString(), anyString(), anyString(), anyString(),
            any(), anyString(), any(), any()))
            .thenReturn(OutboundRouteDto.builder().signatureRequired(false).build());
        when(queueRegistry.ensureQueue(SERVICE)).thenReturn("ebms.inbound.svc." + SERVICE);
    }

    // ── validate ──────────────────────────────────────────────────────────

    @Test
    void validate_knownRouteAndOwnRecipient_passes() {
        assertThatCode(() -> service.validate(header(SERVICE, "send", OWN), false)).doesNotThrowAnyException();
    }

    @Test
    void validate_recipientIsNotOwnOrganisation_isRejected() {
        assertThatThrownBy(() -> service.validate(header(SERVICE, "send", "00000000000000000009"), false))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("ValueNotRecognized"));
        verify(cpaChannelCacheService, never()).getOutboundRoute(any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void validate_noOwnIdentityKnown_skipsRecipientCheck() {
        when(ownIdentityService.getIdentities()).thenReturn(new OwnIdentitiesResponse(List.of(), 0));

        assertThatCode(() -> service.validate(header(SERVICE, "send", "00000000000000000009"), false))
            .doesNotThrowAnyException();
    }

    @Test
    void validate_routeNotInCpa_isRejectedAsValueNotRecognized() {
        when(cpaChannelCacheService.getOutboundRoute(any(), any(), any(), any(), any(), any(), any(), any()))
            .thenThrow(new EbmsException("ROUTE_NOT_FOUND", "geen route"));

        assertThatThrownBy(() -> service.validate(header(SERVICE, "send", OWN), false))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("ValueNotRecognized"));
    }

    @Test
    void validate_ambiguousRoute_stillCountsAsKnownRoute() {
        when(cpaChannelCacheService.getOutboundRoute(any(), any(), any(), any(), any(), any(), any(), any()))
            .thenThrow(new EbmsException("ROUTE_AMBIGUOUS", "meerdere kanalen"));

        assertThatCode(() -> service.validate(header(SERVICE, "send", OWN), false)).doesNotThrowAnyException();
    }

    @Test
    void validate_cpaServiceDown_isTemporary() {
        when(cpaChannelCacheService.getOutboundRoute(any(), any(), any(), any(), any(), any(), any(), any()))
            .thenThrow(new EbmsException("CPA_SERVICE_UNAVAILABLE", "down"));

        assertThatThrownBy(() -> service.validate(header(SERVICE, "send", OWN), false))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("TEMPORARY_FAILURE"));
    }

    @Test
    void validate_cpaRequiresSignatureButMessageIsUnsigned_isSecurityFailure() {
        when(cpaChannelCacheService.getOutboundRoute(any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(OutboundRouteDto.builder().signatureRequired(true).build());

        assertThatThrownBy(() -> service.validate(header(SERVICE, "send", OWN), false))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("SecurityFailure"));
        assertThatCode(() -> service.validate(header(SERVICE, "send", OWN), true)).doesNotThrowAnyException();
    }

    @Test
    void validate_ebmsSystemMessage_skipsCpaRouteCheck() {
        EbxmlMessageHeader pong = header(SoapHelper.EBXML_PING_SERVICE, "Pong", OWN);

        assertThatCode(() -> service.validate(pong, false)).doesNotThrowAnyException();
        verify(cpaChannelCacheService, never()).getOutboundRoute(any(), any(), any(), any(), any(), any(), any(), any());
    }

    // ── publish ───────────────────────────────────────────────────────────

    @Test
    void publish_confirmedByBroker_returnsQueueAndSetsTargetAndHeaders() {
        AtomicReference<Message> sent = new AtomicReference<>();
        doAnswer(invocation -> {
            MessagePostProcessor processor = invocation.getArgument(3);
            sent.set(processor.postProcessMessage(new Message(new byte[0], new MessageProperties())));
            ((CorrelationData) invocation.getArgument(4)).getFuture()
                .complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbitTemplate).convertAndSend(anyString(), anyString(), any(Object.class),
            any(MessagePostProcessor.class), any(CorrelationData.class));
        EbmsInboundMessage message = inbound();

        String queue = service.publish(message);

        assertThat(queue).isEqualTo("ebms.inbound.svc." + SERVICE);
        assertThat(message.getTargetQueue()).isEqualTo(queue);
        verify(rabbitTemplate).convertAndSend(eq("ebms.exchange"), eq(queue), eq(message),
            any(MessagePostProcessor.class), any(CorrelationData.class));
        assertThat(sent.get().getMessageProperties().getHeaders())
            .containsEntry("service", SERVICE)
            .containsEntry("cpaId", CPA_ID)
            .containsEntry("messageId", "msg-1");
    }

    @Test
    void publish_returnedAsUnroutable_isTemporaryAndQueueIsEvicted() {
        doAnswer(invocation -> {
            CorrelationData correlation = invocation.getArgument(4);
            correlation.setReturned(new ReturnedMessage(
                new Message(new byte[0], new MessageProperties()), 312, "NO_ROUTE", "ebms.exchange", "k"));
            correlation.getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbitTemplate).convertAndSend(anyString(), anyString(), any(Object.class),
            any(MessagePostProcessor.class), any(CorrelationData.class));

        assertThatThrownBy(() -> service.publish(inbound()))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("TEMPORARY_FAILURE"));
        verify(queueRegistry).evict(SERVICE);
    }

    @Test
    void publish_brokerNack_isTemporary() {
        doAnswer(invocation -> {
            ((CorrelationData) invocation.getArgument(4)).getFuture()
                .complete(new CorrelationData.Confirm(false, "queue full"));
            return null;
        }).when(rabbitTemplate).convertAndSend(anyString(), anyString(), any(Object.class),
            any(MessagePostProcessor.class), any(CorrelationData.class));

        assertThatThrownBy(() -> service.publish(inbound()))
            .isInstanceOf(EbmsException.class)
            .hasMessageContaining("queue full");
    }

    @Test
    void publish_noConfirmWithinTimeout_isTemporary() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "confirmTimeoutMs", 20L);

        assertThatThrownBy(() -> service.publish(inbound()))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("TEMPORARY_FAILURE"));
        verify(queueRegistry).evict(SERVICE);
    }

    private EbmsInboundMessage inbound() {
        return EbmsInboundMessage.builder()
            .messageId("msg-1").conversationId("conv-1")
            .header(header(SERVICE, "send", OWN)).build();
    }

    private EbxmlMessageHeader header(String serviceValue, String action, String toParty) {
        return EbxmlMessageHeader.builder()
            .cpaId(CPA_ID).conversationId("conv-1")
            .from(List.of(PartyId.builder().value(PARTNER).build()))
            .to(List.of(PartyId.builder().value(toParty).build()))
            .service(ServiceType.builder().value(serviceValue).build())
            .action(action)
            .messageInfo(MessageInfo.builder().messageId("msg-1").timestamp(Instant.now()).build())
            .build();
    }
}
