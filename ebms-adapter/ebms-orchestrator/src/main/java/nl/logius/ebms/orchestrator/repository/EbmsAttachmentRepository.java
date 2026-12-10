package nl.logius.ebms.orchestrator.repository;

import nl.logius.ebms.orchestrator.entity.EbmsAttachmentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface EbmsAttachmentRepository extends JpaRepository<EbmsAttachmentEntity, UUID> {

    List<EbmsAttachmentEntity> findByMessageIdOrderByPartIndex(String messageId);

    List<EbmsAttachmentEntity> findByMessageIdInOrderByMessageIdAscPartIndexAsc(Collection<String> messageIds);

    void deleteByMessageId(String messageId);
}
