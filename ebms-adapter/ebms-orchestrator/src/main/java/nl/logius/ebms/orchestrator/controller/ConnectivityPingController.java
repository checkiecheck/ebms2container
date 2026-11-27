package nl.logius.ebms.orchestrator.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.common.model.cpa.PartyInfoDto;
import nl.logius.ebms.orchestrator.dto.ConnectivityPingRequest;
import nl.logius.ebms.orchestrator.dto.ConnectivityPingResult;
import nl.logius.ebms.orchestrator.service.ConnectivityPingService;
import nl.logius.ebms.orchestrator.service.CpaValidationService;
import nl.logius.ebms.orchestrator.service.OwnIdentityService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;

@RestController
@RequestMapping("/api/admin/cpa")
@RequiredArgsConstructor
public class ConnectivityPingController {

    private final ConnectivityPingService connectivityPingService;
    private final OwnIdentityService ownIdentityService;
    private final CpaValidationService cpaValidationService;

    /**
     * Pingt een ketenpartner. {@code fromPartyId} moet een eigen OIN zijn en een partij in de CPA;
     * anders volgt HTTP 400 en wordt er niets verstuurd.
     */
    @PostMapping("/{cpaId}/partners/{partyId}/ping")
    public ResponseEntity<ConnectivityPingResult> ping(
            @PathVariable String cpaId,
            @PathVariable String partyId,
            @Valid @RequestBody ConnectivityPingRequest request) {
        List<PartyInfoDto> parties;
        try {
            parties = cpaValidationService.getParties(cpaId);
        } catch (EbmsException e) {
            HttpStatus status = e.getErrorCode() != null && e.getErrorCode().startsWith("TEMPORARY_")
                ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.BAD_GATEWAY;
            return ResponseEntity.status(status)
                .body(ConnectivityPingResult.failure(0, e.getMessage(), e.getErrorCode()));
        }

        Optional<String> rejection = ownIdentityService.rejectionReasonForSender(request.fromPartyId(), parties);
        if (rejection.isPresent()) {
            return ResponseEntity.badRequest()
                .body(ConnectivityPingResult.failure(0, rejection.get(), "INVALID_SENDER"));
        }

        ConnectivityPingResult result = connectivityPingService.ping(cpaId, request.fromPartyId(), partyId);
        return ResponseEntity.status(result.success() ? HttpStatus.OK : HttpStatus.BAD_GATEWAY)
            .body(result);
    }
}
