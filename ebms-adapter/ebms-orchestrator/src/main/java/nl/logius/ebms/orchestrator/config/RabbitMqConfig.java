package nl.logius.ebms.orchestrator.config;

import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.slf4j.LoggerFactory;

/**
 * RabbitMQ-configuratie voor de ebms-orchestrator.
 *
 * <p>Definieert de topologie:
 * <pre>
 *   Exchange:  ebms.exchange  (direct, durable)
 *       │
 *       ├─[routing: ebms.inbound.svc.<service>]──► per-service queue (runtime aangemaakt,
 *       │                                           zie InboundQueueRegistry) + eigen DLQ
 *       ├─[routing: outbound]─► Queue: ebms.outbound.messages
 *       └─[routing: audit]────► Queue: ebms.audit.events
 * </pre>
 *
 * <p>Alle queues zijn {@code durable=true} zodat berichten behouden blijven
 * bij herstart van RabbitMQ (Reliable Messaging vereiste).
 */
@Configuration
public class RabbitMqConfig {

    // ── Exchange ─────────────────────────────────────────────────────────────
    public static final String EXCHANGE_EBMS = "ebms.exchange";

    // ── Queues ────────────────────────────────────────────────────────────────
    /** Legacy: niet meer gebonden; blijft bestaan zodat reeds gepubliceerde berichten niet verdwijnen. */
    public static final String QUEUE_INBOUND   = "ebms.inbound.messages";
    /** Uitgaande ebMS2-berichten / ACK's – wachten op verzending. */
    public static final String QUEUE_OUTBOUND  = "ebms.outbound.messages";
    /** Audit-events – forwarden naar auditor-service. */
    public static final String QUEUE_AUDIT     = "ebms.audit.events";
    /** ACK-events – notificatie aan backoffice dat een rm-bericht definitief DELIVERED is. */
    public static final String QUEUE_ACK       = "ebms.ack.events";
    /** Asynchrone ebMS2 ACK-taken – durable verzending naar de oorspronkelijke verzender. */
    public static final String QUEUE_ASYNC_ACK  = "ebms.async.ack.messages";
    /** Asynchrone Ping/Pong-taken – durable verzending naar de oorspronkelijke verzender. */
    public static final String QUEUE_ASYNC_PONG = "ebms.async.pong.messages";
    /** Dead Letter Queue voor berichten die definitief gefaald zijn. */
    public static final String QUEUE_DLQ       = "ebms.dlq";

    // ── Routing keys ─────────────────────────────────────────────────────────
    /** Legacy, zie {@link #QUEUE_INBOUND}. */
    public static final String ROUTING_INBOUND  = "inbound";
    public static final String ROUTING_OUTBOUND = "outbound";
    public static final String ROUTING_AUDIT    = "audit";
    public static final String ROUTING_ACK      = "ack";
    public static final String ROUTING_ASYNC_ACK = "async-ack";
    public static final String ROUTING_ASYNC_PONG = "async-pong";

    // ── Exchange bean ─────────────────────────────────────────────────────────

    @Bean
    public DirectExchange ebmsExchange() {
        return ExchangeBuilder
                .directExchange(EXCHANGE_EBMS)
                .durable(true)
                .build();
    }

    // ── Queue beans ───────────────────────────────────────────────────────────

    @Bean
    public Queue inboundQueue() {
        return QueueBuilder.durable(QUEUE_INBOUND)
                .withArgument("x-dead-letter-exchange", "")
                .withArgument("x-dead-letter-routing-key", QUEUE_DLQ)
                .build();
    }

    @Bean
    public Queue outboundQueue() {
        return QueueBuilder.durable(QUEUE_OUTBOUND)
                .withArgument("x-dead-letter-exchange", "")
                .withArgument("x-dead-letter-routing-key", QUEUE_DLQ)
                .build();
    }

    @Bean
    public Queue auditQueue() {
        return QueueBuilder.durable(QUEUE_AUDIT).build();
    }

    @Bean
    public Queue ackQueue() {
        return QueueBuilder.durable(QUEUE_ACK).build();
    }

    @Bean
    public Queue asyncAckQueue() {
        return QueueBuilder.durable(QUEUE_ASYNC_ACK)
            .withArgument("x-dead-letter-exchange", "")
            .withArgument("x-dead-letter-routing-key", QUEUE_DLQ)
            .build();
    }

    @Bean
    public Queue asyncPongQueue() {
        return QueueBuilder.durable(QUEUE_ASYNC_PONG)
            .withArgument("x-dead-letter-exchange", "")
            .withArgument("x-dead-letter-routing-key", QUEUE_DLQ)
            .build();
    }

    @Bean
    public Queue deadLetterQueue() {
        return QueueBuilder.durable(QUEUE_DLQ).build();
    }

    // ── Bindings ──────────────────────────────────────────────────────────────

    @Bean
    public Binding outboundBinding(Queue outboundQueue, DirectExchange ebmsExchange) {
        return BindingBuilder.bind(outboundQueue).to(ebmsExchange).with(ROUTING_OUTBOUND);
    }

    @Bean
    public Binding auditBinding(Queue auditQueue, DirectExchange ebmsExchange) {
        return BindingBuilder.bind(auditQueue).to(ebmsExchange).with(ROUTING_AUDIT);
    }

    @Bean
    public Binding ackBinding(Queue ackQueue, DirectExchange ebmsExchange) {
        return BindingBuilder.bind(ackQueue).to(ebmsExchange).with(ROUTING_ACK);
    }

    @Bean
    public Binding asyncAckBinding(Queue asyncAckQueue, DirectExchange ebmsExchange) {
        return BindingBuilder.bind(asyncAckQueue).to(ebmsExchange).with(ROUTING_ASYNC_ACK);
    }

    @Bean
    public Binding asyncPongBinding(Queue asyncPongQueue, DirectExchange ebmsExchange) {
        return BindingBuilder.bind(asyncPongQueue).to(ebmsExchange).with(ROUTING_ASYNC_PONG);
    }

    // ── Listener Container Factory (manual ack) ───────────────────────────────

    /**
     * Configureert manual acknowledgment mode voor alle {@code @RabbitListener} methoden.
     *
    * <p>Vereist voor de expliciete ACK/NACK-afhandeling in
    * {@link nl.logius.ebms.orchestrator.service.OutboundMessageService}. Tijdelijke outbound-
    * fouten worden na persistente registratie ge-ACK't en later door de database-scheduler
    * opnieuw gepubliceerd; permanente fouten worden met {@code requeue=false} naar de DLQ
    * gestuurd.
     */
    @Bean
    public SimpleRabbitListenerContainerFactory rabbitListenerContainerFactory(
            ConnectionFactory connectionFactory,
            MessageConverter jsonMessageConverter) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setMessageConverter(jsonMessageConverter);
        factory.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        return factory;
    }

    // ── Jackson JSON message converter ────────────────────────────────────────

    @Bean
    public MessageConverter jsonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    @Primary
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory,
                                          MessageConverter jsonMessageConverter) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMessageConverter(jsonMessageConverter);
        return template;
    }

    /** Inbound-publicatie: mandatory, zodat een onroutbaar bericht terugkomt i.p.v. stil te verdwijnen. */
    @Bean
    public RabbitTemplate inboundRabbitTemplate(ConnectionFactory connectionFactory,
                                                 MessageConverter jsonMessageConverter) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMessageConverter(jsonMessageConverter);
        template.setMandatory(true);
        template.setReturnsCallback(returned -> LoggerFactory.getLogger(RabbitMqConfig.class).error(
            "[INBOUND] Bericht onroutbaar teruggegeven door broker: routingKey={} reply={}",
            returned.getRoutingKey(), returned.getReplyText()));
        return template;
    }
}
