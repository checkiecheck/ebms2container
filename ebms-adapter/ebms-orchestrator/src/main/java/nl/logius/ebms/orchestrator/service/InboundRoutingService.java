package nl.logius.ebms.orchestrator.service;

import lombok.extern.slf4j.Slf4j;
import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.common.model.amqp.EbmsInboundMessage;
import nl.logius.ebms.common.model.cpa.OutboundRouteDto;
import nl.logius.ebms.common.model.ebxml.EbxmlMessageHeader;
import nl.logius.ebms.orchestrator.config.RabbitMqConfig;
import nl.logius.ebms.orchestrator.dto.OwnIdentitiesResponse;
import nl.logius.ebms.orchestrator.soap.SoapHelper;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Valideert en routeert een inbound bericht naar de queue van zijn CPA-service.
 *
 * <p>Een bericht wordt pas als afgeleverd beschouwd (en de partner pas ge-ACK't) nadat de
 * broker de publicatie heeft bevestigd en het bericht niet als onroutbaar is teruggegeven.
 */
@Service
@Slf4j
public class InboundRoutingService {

    private final InboundQueueRegistry queueRegistry;
    private final RabbitTemplate inboundRabbitTemplate;
    private final OwnIdentityService ownIdentityService;
    private final CpaChannelCacheService cpaChannelCacheService;

    public InboundRoutingService(InboundQueueRegistry queueRegistry,
            @Qualifier("inboundRabbitTemplate") RabbitTemplate inboundRabbitTemplate,
            OwnIdentityService ownIdentityService,
            CpaChannelCacheService cpaChannelCacheService) {
        this.queueRegistry = queueRegistry;
        this.inboundRabbitTemplate = inboundRabbitTemplate;
        this.ownIdentityService = ownIdentityService;
        this.cpaChannelCacheService = cpaChannelCacheService;
    }

    @Value("${ebms.inbound.enforce-own-party-validation:true}")
    private boolean enforceOwnParty = true;

    @Value("${ebms.inbound.enforce-cpa-route-validation:true}")
    private boolean enforceCpaRoute = true;

    @Value("${ebms.inbound.enforce-cpa-signature:true}")
    private boolean enforceCpaSignature = true;

    @Value("${ebms.inbound.publish-confirm-timeout-ms:5000}")
    private long confirmTimeoutMs = 5000;

    /** ebMS-systeemberichten (Pong, MessageError) worden door de orchestrator zelf afgehandeld. */
    public static boolean isEbmsSystemMessage(EbxmlMessageHeader header) {
        return header.getService() != null
            && SoapHelper.EBXML_PING_SERVICE.equals(header.getService().getValue());
    }

    /**
     * Controleert ontvanger en (voor business-berichten) service/action tegen de CPA.
     *
     * @throws EbmsException {@code ValueNotRecognized} bij een onbekende ontvanger of route,
     *         {@code SecurityFailure} bij een ontbrekende verplichte handtekening,
     *         {@code TEMPORARY_FAILURE} als de CPA-service niet bereikbaar is
     */
    public void validate(EbxmlMessageHeader header, boolean signaturePresent) {
        String toPartyId = firstPartyId(header.getTo());
        validateOwnParty(toPartyId);
        if (isEbmsSystemMessage(header)) {
            return;
        }
        if (!enforceCpaRoute) {
            return;
        }

        OutboundRouteDto route = findRoute(header, toPartyId);
        if (enforceCpaSignature && route != null && route.isSignatureRequired() && !signaturePresent) {
            throw new EbmsException("SecurityFailure",
                "Signature verification failed: CPA requires a signed message");
        }
    }

    /** Null als de route bestaat maar niet eenduidig is (meerdere kanalen). */
    private OutboundRouteDto findRoute(EbxmlMessageHeader header, String toPartyId) {
        try {
            return cpaChannelCacheService.getOutboundRoute(header.getCpaId(),
                firstPartyId(header.getFrom()), toPartyId, header.getService().getValue(),
                header.getService().getType(), header.getAction(),
                header.getFromRole(), header.getToRole());
        } catch (EbmsException e) {
            if ("ROUTE_AMBIGUOUS".equals(e.getErrorCode())) {
                return null;
            }
            if ("ROUTE_NOT_FOUND".equals(e.getErrorCode())) {
                throw new EbmsException("ValueNotRecognized",
                    "Service/action is niet toegestaan volgens de CPA: service="
                        + header.getService().getValue() + " action=" + header.getAction());
            }
            if ("CPA_SERVICE_UNAVAILABLE".equals(e.getErrorCode())) {
                throw new EbmsException("TEMPORARY_FAILURE", "CPA-service tijdelijk niet beschikbaar", e);
            }
            throw e;
        }
    }

    /** Declareert zo nodig de service-queue en publiceert met broker-confirm; geeft de queue terug. */
    public String publish(EbmsInboundMessage message) {
        String service = message.getHeader().getService().getValue();
        String queue = queueRegistry.ensureQueue(service);
        message.setTargetQueue(queue);

        CorrelationData correlation = new CorrelationData(message.getMessageId());
        try {
            inboundRabbitTemplate.convertAndSend(RabbitMqConfig.EXCHANGE_EBMS, queue, message, m -> {
                m.getMessageProperties().setHeader("service", service);
                m.getMessageProperties().setHeader("cpaId", message.getHeader().getCpaId());
                m.getMessageProperties().setHeader("messageId", message.getMessageId());
                return m;
            }, correlation);
            CorrelationData.Confirm confirm = correlation.getFuture()
                .get(confirmTimeoutMs, TimeUnit.MILLISECONDS);
            if (correlation.getReturned() != null) {
                queueRegistry.evict(service);
                throw new EbmsException("TEMPORARY_FAILURE",
                    "Inbound queue " + queue + " is niet routeerbaar (queue ontbreekt of is niet gebonden)");
            }
            if (!confirm.isAck()) {
                throw new EbmsException("TEMPORARY_FAILURE",
                    "Broker heeft publicatie naar " + queue + " niet bevestigd: " + confirm.getReason());
            }
            return queue;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EbmsException("TEMPORARY_FAILURE", "Publicatie onderbroken", e);
        } catch (ExecutionException | TimeoutException | AmqpException e) {
            queueRegistry.evict(service);
            throw new EbmsException("TEMPORARY_FAILURE",
                "Inbound delivery temporarily unavailable", e);
        }
    }

    private void validateOwnParty(String toPartyId) {
        if (!enforceOwnParty) {
            return;
        }
        var identities = ownIdentityService.getIdentities().identities();
        if (identities.isEmpty()) {
            log.warn("[INBOUND] Geen eigen identiteit bekend; eb:To/PartyId niet gecontroleerd");
            return;
        }
        boolean own = toPartyId != null && identities.stream()
            .map(OwnIdentitiesResponse.Identity::oin)
            .anyMatch(toPartyId.trim()::equals);
        if (!own) {
            throw new EbmsException("ValueNotRecognized",
                "Ontvanger (eb:To/PartyId) is geen eigen organisatie: " + toPartyId);
        }
    }

    private static String firstPartyId(java.util.List<nl.logius.ebms.common.model.ebxml.PartyId> parties) {
        return parties == null || parties.isEmpty() ? null : parties.get(0).getValue();
    }
}
