package nl.logius.ebms.orchestrator.payload;

/**
 * Opslag voor de bytes van ebMS2-bijlagen. Berichten en database bevatten alleen verwijzingen.
 */
public interface PayloadStore {

    /**
     * Leest de bytes achter een verwijzing.
     *
     * @throws nl.logius.ebms.common.exception.EbmsException {@code PAYLOAD_NOT_FOUND} of {@code PAYLOAD_TOO_LARGE}
     */
    byte[] read(String ref);

    /**
     * Schrijft bytes onder {@code folder/name} en geeft de verwijzing terug.
     *
     * @throws nl.logius.ebms.common.exception.EbmsException {@code PAYLOAD_TOO_LARGE}
     */
    String write(String folder, String name, byte[] content);
}
