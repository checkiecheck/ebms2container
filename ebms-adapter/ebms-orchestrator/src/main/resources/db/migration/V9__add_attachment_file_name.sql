-- Herkenbare bestandsnaam van een bijlage (alleen voor beheer/weergave; nooit gebruikt als pad in de payload-store).
ALTER TABLE ebms_attachment ADD COLUMN file_name VARCHAR(255);

COMMENT ON COLUMN ebms_attachment.file_name IS
    'Originele bestandsnaam: uit BO-aanlevering, MIME Content-Disposition of <bestandsnaam> in de payload; kan NULL zijn';
