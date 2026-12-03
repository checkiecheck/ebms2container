package nl.logius.ebms.orchestrator.service;

import nl.logius.ebms.common.exception.EbmsException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.AmqpIOException;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class InboundQueueRegistryTest {

    private final AmqpAdmin amqpAdmin = mock(AmqpAdmin.class);
    private InboundQueueRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new InboundQueueRegistry(amqpAdmin);
    }

    @Test
    void ensureQueue_declaresQueueDlqAndBindingOnce() {
        String queue = registry.ensureQueue("urn:osb:service:zaak");
        registry.ensureQueue("urn:osb:service:zaak");

        assertThat(queue).isEqualTo("ebms.inbound.svc.urn:osb:service:zaak");
        ArgumentCaptor<Queue> queues = ArgumentCaptor.forClass(Queue.class);
        verify(amqpAdmin, times(2)).declareQueue(queues.capture());
        Queue dlq = queues.getAllValues().get(0);
        Queue main = queues.getAllValues().get(1);
        assertThat(dlq.getName()).isEqualTo("ebms.inbound.dlq.svc.urn:osb:service:zaak");
        assertThat(main.isDurable()).isTrue();
        assertThat(main.getArguments())
            .containsEntry("x-dead-letter-exchange", "")
            .containsEntry("x-dead-letter-routing-key", dlq.getName())
            .doesNotContainKey("x-max-length-bytes");
        ArgumentCaptor<Binding> binding = ArgumentCaptor.forClass(Binding.class);
        verify(amqpAdmin, times(1)).declareBinding(binding.capture());
        assertThat(binding.getValue().getRoutingKey()).isEqualTo(queue);
    }

    @Test
    void ensureQueue_withMaxLength_rejectsPublishWhenFull() {
        ReflectionTestUtils.setField(registry, "maxLengthBytes", 1024L);

        registry.ensureQueue("svc");

        ArgumentCaptor<Queue> queues = ArgumentCaptor.forClass(Queue.class);
        verify(amqpAdmin, times(2)).declareQueue(queues.capture());
        assertThat(queues.getAllValues().get(1).getArguments())
            .containsEntry("x-max-length-bytes", 1024L)
            .containsEntry("x-overflow", "reject-publish");
    }

    @Test
    void ensureQueue_brokerFailure_isTemporaryAndNotCached() {
        doThrow(new AmqpIOException(new IOException("down"))).when(amqpAdmin).declareQueue(any());

        assertThatThrownBy(() -> registry.ensureQueue("svc"))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("TEMPORARY_FAILURE"));

        org.mockito.Mockito.reset(amqpAdmin);
        registry.ensureQueue("svc");
        verify(amqpAdmin, times(2)).declareQueue(any());
    }

    @Test
    void evict_forcesRedeclaration() {
        registry.ensureQueue("svc");
        registry.evict("svc");
        registry.ensureQueue("svc");

        verify(amqpAdmin, times(2)).declareBinding(any(Binding.class));
    }

    @Test
    void slug_unsafeOrTooLongNames_getHashSuffixAndStayUnique() {
        String unsafe = InboundQueueRegistry.slug("urn:a b/c");
        String otherUnsafe = InboundQueueRegistry.slug("urn:a_b/c");
        String tooLong = InboundQueueRegistry.slug("x".repeat(400));

        assertThat(unsafe).startsWith("urn:a_b_c-").isNotEqualTo(otherUnsafe);
        assertThat(tooLong).hasSizeLessThanOrEqualTo(180);
        assertThat(InboundQueueRegistry.slug("urn:safe:name")).isEqualTo("urn:safe:name");
    }

    @Test
    void queueNames_differFromLegacyQueueAndDlqNamespace() {
        assertThat(InboundQueueRegistry.queueName("messages")).isNotEqualTo("ebms.inbound.messages");
        assertThat(InboundQueueRegistry.queueName("x.dlq"))
            .isNotEqualTo("ebms.inbound.dlq.svc.x");
    }
}
