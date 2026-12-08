package nl.logius.ebms.orchestrator.payload;

import java.io.InputStream;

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
     * Opent de inhoud achter een verwijzing als stream, zodat grote bestanden niet in het geheugen komen.
     * De aanroeper sluit de stream.
     *
     * @throws nl.logius.ebms.common.exception.EbmsException {@code PAYLOAD_NOT_FOUND} of {@code PAYLOAD_TOO_LARGE}
     */
    PayloadContent open(String ref);

    /**
     * Schrijft bytes onder {@code folder/name} en geeft de verwijzing terug.
     *
     * @throws nl.logius.ebms.common.exception.EbmsException {@code PAYLOAD_TOO_LARGE}
     */
    String write(String folder, String name, byte[] content);

    /**
     * Streamt de inhoud onder {@code folder/name} zonder die volledig in het geheugen te laden en
     * bepaalt onderweg grootte en SHA-256.
     *
     * @throws nl.logius.ebms.common.exception.EbmsException {@code PAYLOAD_TOO_LARGE} of
     *         {@code TEMPORARY_FAILURE}
     */
    StoredPayload store(String folder, String name, InputStream content);
}
