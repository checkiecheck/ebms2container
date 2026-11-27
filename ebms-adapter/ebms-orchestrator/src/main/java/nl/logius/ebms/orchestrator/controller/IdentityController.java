package nl.logius.ebms.orchestrator.controller;

import lombok.RequiredArgsConstructor;
import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.orchestrator.dto.OwnIdentitiesResponse;
import nl.logius.ebms.orchestrator.dto.OwnPartyResponse;
import nl.logius.ebms.orchestrator.service.CpaValidationService;
import nl.logius.ebms.orchestrator.service.OwnIdentityService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Read-only endpoints waarmee de Admin UI de eigen identiteit van deze adapter kan zien.
 * Alleen publieke gegevens (OIN, subject, geldigheid); nooit sleutelmateriaal of keystore-aliassen.
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class IdentityController {

    private final OwnIdentityService ownIdentityService;
    private final CpaValidationService cpaValidationService;

    @GetMapping("/identity")
    public OwnIdentitiesResponse identity() {
        return ownIdentityService.getIdentities();
    }

    @GetMapping("/cpa/{cpaId}/own-party")
    public OwnPartyResponse ownParty(@PathVariable String cpaId) {
        try {
            return ownIdentityService.resolveOwnParty(cpaId, cpaValidationService.getParties(cpaId));
        } catch (EbmsException e) {
            HttpStatus status = e.getErrorCode() != null && e.getErrorCode().startsWith("TEMPORARY_")
                ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY;
            throw new ResponseStatusException(status, e.getMessage(), e);
        }
    }
}
