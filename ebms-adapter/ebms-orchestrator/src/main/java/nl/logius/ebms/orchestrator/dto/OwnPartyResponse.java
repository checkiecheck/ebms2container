package nl.logius.ebms.orchestrator.dto;

import java.util.List;

/**
 * Welke partij in een CPA de eigen organisatie is.
 *
 * <p>Statussen:
 * <ul>
 *   <li>{@code OK} – precies één partij is eigen; de overige zijn ketenpartners</li>
 *   <li>{@code LOOPBACK} – alle partijen zijn eigen (bv. multitenant-CPA tussen twee tenants);
 *       de richting maakt niet uit. {@code ownPartyId} is de eerste partij uit de CPA.</li>
 *   <li>{@code AMBIGUOUS} – meerdere, maar niet alle partijen zijn eigen</li>
 *   <li>{@code UNKNOWN} – geen enkele partij is eigen, de CPA heeft geen partijen met geldig OIN,
 *       of er is geen eigen identiteit beschikbaar</li>
 * </ul>
 */
public record OwnPartyResponse(
    String cpaId,
    Status status,
    String ownPartyId,
    List<String> partnerPartyIds,
    String message
) {

    public enum Status { OK, LOOPBACK, AMBIGUOUS, UNKNOWN }
}
