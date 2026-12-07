-- Bijlagen (ebMS2 payload containers) per bericht; de bytes staan in de payload-store.
CREATE TABLE ebms_attachment (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    message_id    VARCHAR(255) NOT NULL REFERENCES ebms_message (message_id) ON DELETE CASCADE,
    part_index    INT          NOT NULL,
    content_id    VARCHAR(255) NOT NULL,
    content_type  VARCHAR(255) NOT NULL,
    size_bytes    BIGINT       NOT NULL,
    sha256        VARCHAR(64)  NOT NULL,
    ref           VARCHAR(500) NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_attachment_part UNIQUE (message_id, part_index)
);

COMMENT ON TABLE ebms_attachment IS
    'Bijlagen per bericht (Content-ID, type, grootte, SHA-256 en verwijzing naar de payload-store)';
