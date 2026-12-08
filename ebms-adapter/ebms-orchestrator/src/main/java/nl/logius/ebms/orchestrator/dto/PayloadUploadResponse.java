package nl.logius.ebms.orchestrator.dto;

/**
 * Antwoord op een payload-upload. {@code ref}, {@code contentType}, {@code size} en {@code sha256}
 * kunnen ongewijzigd als bijlage ({@code attachments[]}) in het uitgaande AMQP-bericht worden gezet.
 */
public record PayloadUploadResponse(String ref, String contentType, long size, String sha256) {
}
