package nl.logius.ebms.orchestrator.service;

import lombok.extern.slf4j.Slf4j;
import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.orchestrator.config.RabbitMqConfig;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Maakt per CPA-service een durable inbound-queue (plus DLQ) aan bij het eerste bericht.
 *
 * <p>Alleen aanroepen voor services die tegen de CPA zijn gevalideerd; anders kan een partner
 * willekeurig veel queues laten aanmaken.
 */
@Component
@Slf4j
public class InboundQueueRegistry {

    static final String QUEUE_PREFIX = "ebms.inbound.svc.";
    static final String DLQ_PREFIX = "ebms.inbound.dlq.svc.";
    private static final int MAX_SLUG_LENGTH = 180;

    private final AmqpAdmin amqpAdmin;
    private final Map<String, String> queueByService = new ConcurrentHashMap<>();

    @Value("${ebms.inbound.queue-max-length-bytes:0}")
    private long maxLengthBytes;

    public InboundQueueRegistry(AmqpAdmin amqpAdmin) {
        this.amqpAdmin = amqpAdmin;
    }

    /** Geeft de queuenaam voor de service terug en declareert queue + DLQ + binding indien nodig. */
    public String ensureQueue(String service) {
        String cached = queueByService.get(service);
        if (cached != null) {
            return cached;
        }
        String queueName = declare(service);
        queueByService.put(service, queueName);
        return queueName;
    }

    /** Vergeet de declaratie zodat de volgende publicatie de queue opnieuw declareert. */
    public void evict(String service) {
        queueByService.remove(service);
    }

    public static String queueName(String service) {
        return QUEUE_PREFIX + slug(service);
    }

    private String declare(String service) {
        String slug = slug(service);
        String queueName = QUEUE_PREFIX + slug;
        String dlqName = DLQ_PREFIX + slug;
        try {
            amqpAdmin.declareQueue(QueueBuilder.durable(dlqName).build());
            QueueBuilder builder = QueueBuilder.durable(queueName)
                .withArgument("x-dead-letter-exchange", "")
                .withArgument("x-dead-letter-routing-key", dlqName);
            if (maxLengthBytes > 0) {
                builder.withArgument("x-max-length-bytes", maxLengthBytes)
                    .withArgument("x-overflow", "reject-publish");
            }
            Queue queue = builder.build();
            amqpAdmin.declareQueue(queue);
            amqpAdmin.declareBinding(new Binding(queueName, Binding.DestinationType.QUEUE,
                RabbitMqConfig.EXCHANGE_EBMS, queueName, null));
            log.info("[INBOUND-QUEUE] Queue gedeclareerd: service={} queue={}", service, queueName);
            return queueName;
        } catch (AmqpException e) {
            throw new EbmsException("TEMPORARY_FAILURE",
                "Inbound queue kon niet worden aangemaakt", e);
        }
    }

    /** Veilige queuenaam; afwijkende of te lange namen krijgen een hash-suffix tegen botsingen. */
    static String slug(String service) {
        String clean = service.replaceAll("[^A-Za-z0-9._:-]", "_");
        if (clean.equals(service) && clean.length() <= MAX_SLUG_LENGTH) {
            return clean;
        }
        String hash = sha256Prefix(service);
        return clean.substring(0, Math.min(clean.length(), MAX_SLUG_LENGTH - hash.length() - 1))
            + "-" + hash;
    }

    private static String sha256Prefix(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
