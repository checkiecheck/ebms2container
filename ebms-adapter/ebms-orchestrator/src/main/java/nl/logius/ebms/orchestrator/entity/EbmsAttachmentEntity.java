package nl.logius.ebms.orchestrator.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/** JPA-entiteit voor {@code ebms_attachment}. */
@Entity
@Table(name = "ebms_attachment")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EbmsAttachmentEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "message_id", nullable = false, length = 255)
    private String messageId;

    @Column(name = "part_index", nullable = false)
    private int partIndex;

    @Column(name = "content_id", nullable = false, length = 255)
    private String contentId;

    @Column(name = "content_type", nullable = false, length = 255)
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "sha256", nullable = false, length = 64)
    private String sha256;

    @Column(name = "ref", nullable = false, length = 500)
    private String ref;

    @Column(name = "file_name", length = 255)
    private String fileName;
}
