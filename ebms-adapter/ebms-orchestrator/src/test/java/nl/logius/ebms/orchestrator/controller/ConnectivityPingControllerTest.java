package nl.logius.ebms.orchestrator.controller;

import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.common.model.cpa.PartyInfoDto;
import nl.logius.ebms.orchestrator.dto.ConnectivityPingRequest;
import nl.logius.ebms.orchestrator.dto.ConnectivityPingResult;
import nl.logius.ebms.orchestrator.service.ConnectivityPingService;
import nl.logius.ebms.orchestrator.service.CpaValidationService;
import nl.logius.ebms.orchestrator.service.OwnIdentityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConnectivityPingControllerTest {

    private final ConnectivityPingService service = mock(ConnectivityPingService.class);
    private final OwnIdentityService ownIdentityService = mock(OwnIdentityService.class);
    private final CpaValidationService cpaValidationService = mock(CpaValidationService.class);
    private final ConnectivityPingController controller =
        new ConnectivityPingController(service, ownIdentityService, cpaValidationService);
    private final List<PartyInfoDto> parties = List.of(PartyInfoDto.builder().oin("from").build());

    @BeforeEach
    void setUp() {
        when(cpaValidationService.getParties("cpa-1")).thenReturn(parties);
        when(ownIdentityService.rejectionReasonForSender("from", parties)).thenReturn(Optional.empty());
    }

    @Test
    void ping_success_returnsHttp200() {
        when(service.ping("cpa-1", "from", "partner"))
            .thenReturn(ConnectivityPingResult.success(142));

        ResponseEntity<ConnectivityPingResult> response = controller.ping(
            "cpa-1", "partner", new ConnectivityPingRequest("from"));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isEqualTo(ConnectivityPingResult.success(142));
    }

    @Test
    void ping_failure_returnsBadGatewayWithErrorDetail() {
        ConnectivityPingResult failure = ConnectivityPingResult.failure(
            87, "SSLHandshakeException: certificate_unknown", "CONNECTION_ERROR");
        when(service.ping("cpa-1", "from", "partner")).thenReturn(failure);

        ResponseEntity<ConnectivityPingResult> response = controller.ping(
            "cpa-1", "partner", new ConnectivityPingRequest("from"));

        assertThat(response.getStatusCode().value()).isEqualTo(502);
        assertThat(response.getBody()).isEqualTo(failure);
    }

    @Test
    void ping_senderNotAllowed_returns400AndSendsNothing() {
        when(ownIdentityService.rejectionReasonForSender("stranger", parties))
            .thenReturn(Optional.of("fromPartyId stranger is geen eigen OIN"));

        ResponseEntity<ConnectivityPingResult> response = controller.ping(
            "cpa-1", "partner", new ConnectivityPingRequest("stranger"));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().errorCode()).isEqualTo("INVALID_SENDER");
        assertThat(response.getBody().message()).contains("geen eigen OIN");
        verify(service, never()).ping(anyString(), anyString(), anyString());
    }

    @Test
    void ping_cpaServiceTemporarilyDown_returns503AndSendsNothing() {
        when(cpaValidationService.getParties("cpa-1"))
            .thenThrow(new EbmsException("TEMPORARY_FAILURE", "CPA-service tijdelijk niet beschikbaar"));

        ResponseEntity<ConnectivityPingResult> response = controller.ping(
            "cpa-1", "partner", new ConnectivityPingRequest("from"));

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        verify(service, never()).ping(anyString(), anyString(), anyString());
    }
}
