-- Queue waarop een inbound bericht voor de BO-app is gepubliceerd (per service).
ALTER TABLE ebms_message ADD COLUMN IF NOT EXISTS target_queue VARCHAR(255);

COMMENT ON COLUMN ebms_message.target_queue IS
    'AMQP-queue (ebms.inbound.svc.<service>) waarop het inbound bericht is gepubliceerd';
