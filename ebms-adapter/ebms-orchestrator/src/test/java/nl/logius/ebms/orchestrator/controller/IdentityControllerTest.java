package nl.logius.ebms.orchestrator.controller;

import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.common.model.cpa.PartyInfoDto;
import nl.logius.ebms.orchestrator.dto.OwnIdentitiesResponse;
import nl.logius.ebms.orchestrator.dto.OwnPartyResponse;
import nl.logius.ebms.orchestrator.service.CpaValidationService;
import nl.logius.ebms.orchestrator.service.OwnIdentityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class IdentityControllerTest {

    private final OwnIdentityService ownIdentityService = mock(OwnIdentityService.class);
    private final CpaValidationService cpaValidationService = mock(CpaValidationService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new IdentityController(ownIdentityService, cpaValidationService)).build();
    }

    @Test
    void identity_returnsOnlyPublicFields() throws Exception {
        when(ownIdentityService.getIdentities()).thenReturn(new OwnIdentitiesResponse(
            List.of(new OwnIdentitiesResponse.Identity("00000001851407742000", "CN=x",
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2027-01-01T00:00:00Z"))), 1));

        mvc.perform(get("/api/admin/identity"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.identities[0].oin").value("00000001851407742000"))
            .andExpect(jsonPath("$.identities[0].alias").doesNotExist())
            .andExpect(jsonPath("$.keyEntriesWithoutOin").value(1));
    }

    @Test
    void ownParty_returnsResolution() throws Exception {
        List<PartyInfoDto> parties = List.of(PartyInfoDto.builder().partyId("A").build());
        when(cpaValidationService.getParties("cpa-1")).thenReturn(parties);
        when(ownIdentityService.resolveOwnParty("cpa-1", parties)).thenReturn(new OwnPartyResponse(
            "cpa-1", OwnPartyResponse.Status.OK, "00000001851407742000", List.of("00000002003214345002"), null));

        mvc.perform(get("/api/admin/cpa/cpa-1/own-party"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("OK"))
            .andExpect(jsonPath("$.ownPartyId").value("00000001851407742000"))
            .andExpect(jsonPath("$.partnerPartyIds[0]").value("00000002003214345002"));
    }

    @Test
    void ownParty_cpaServiceTemporarilyDown_is503() throws Exception {
        when(cpaValidationService.getParties("cpa-1"))
            .thenThrow(new EbmsException("TEMPORARY_FAILURE", "CPA-service tijdelijk niet beschikbaar"));

        mvc.perform(get("/api/admin/cpa/cpa-1/own-party")).andExpect(status().isServiceUnavailable());
    }

    @Test
    void ownParty_otherCpaFailure_is502() throws Exception {
        when(cpaValidationService.getParties("cpa-1"))
            .thenThrow(new EbmsException("CPA_SERVICE_UNAVAILABLE", "kapot"));

        mvc.perform(get("/api/admin/cpa/cpa-1/own-party")).andExpect(status().isBadGateway());
    }
}
