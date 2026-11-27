package nl.logius.ebms.orchestrator.dto;

import java.time.Instant;
import java.util.List;

/**
 * Publieke identiteit van deze adapter, afgeleid uit de key-entries van de keystore.
 * Bevat bewust geen aliassen, paden of sleutelmateriaal.
 *
 * @param identities           eigen OIN's, ontdubbeld
 * @param keyEntriesWithoutOin aantal key-entries waarvan het certificaat geen geldig OIN in het subject heeft
 */
public record OwnIdentitiesResponse(List<Identity> identities, int keyEntriesWithoutOin) {

    public record Identity(String oin, String subject, Instant validFrom, Instant validUntil) {
    }
}
