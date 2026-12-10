package nl.logius.ebms.orchestrator.dto;

import nl.logius.ebms.common.model.amqp.PayloadAttachment;
import nl.logius.ebms.orchestrator.entity.EbmsMessageEntity;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MessageDtoTest {

    @Test
    void fromExposesExactPersistedErrorMessageForAdminUi() {
        EbmsMessageEntity entity = EbmsMessageEntity.builder()
            .errorMessage("[CPA_ROLE_MISMATCH] Given role 'Consumer' does not match CPA role 'Sender'")
            .build();

        MessageDto dto = MessageDto.from(entity);

        assertThat(dto.errorMessage()).isEqualTo(
            "[CPA_ROLE_MISMATCH] Given role 'Consumer' does not match CPA role 'Sender'");
    }

    @Test
    void fromWithAttachmentsExposesCountAndKnownFileNamesForTheList() {
        EbmsMessageEntity entity = EbmsMessageEntity.builder().build();

        MessageDto dto = MessageDto.from(entity, List.of(
            PayloadAttachment.builder().fileName("18014093-2026.xbrl").build(),
            PayloadAttachment.builder().build()));

        assertThat(dto.attachmentCount()).isEqualTo(2);
        assertThat(dto.attachmentFileNames()).containsExactly("18014093-2026.xbrl");
        assertThat(MessageDto.from(entity).attachmentCount()).isZero();
    }
}
