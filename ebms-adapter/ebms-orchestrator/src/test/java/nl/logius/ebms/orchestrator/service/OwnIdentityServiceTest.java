package nl.logius.ebms.orchestrator.service;

import nl.logius.ebms.common.model.cpa.PartyInfoDto;
import nl.logius.ebms.orchestrator.dto.OwnIdentitiesResponse;
import nl.logius.ebms.orchestrator.dto.OwnPartyResponse;
import nl.logius.ebms.orchestrator.dto.OwnPartyResponse.Status;
import nl.logius.ebms.orchestrator.soap.EbmsOutboundSSLProperties;
import nl.logius.ebms.orchestrator.soap.TestPki;
import nl.logius.ebms.orchestrator.soap.TestPki.Identity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OwnIdentityServiceTest {

    private static final String OWN = "00000001851407742000";
    private static final String OTHER_OWN = "00000004003214345001";
    private static final String PARTNER = "00000002003214345002";

    @TempDir Path dir;

    private EbmsOutboundSSLProperties props;
    private Identity ca;
    private OwnIdentityService service;

    @BeforeEach
    void setUp() throws Exception {
        ca = TestPki.newCa("ca");
        props = new EbmsOutboundSSLProperties();
        props.setKeystorePassword(new String(TestPki.PASSWORD));
        service = new OwnIdentityService(props);
    }

    private Path keystore(Map<String, Identity> keys) throws Exception {
        Path file = dir.resolve("keystore.p12");
        TestPki.write(TestPki.keyStore(new LinkedHashMap<>(keys), Map.of()), file);
        props.setKeystorePath(file.toString());
        return file;
    }

    private static PartyInfoDto party(String oin) {
        return PartyInfoDto.builder().partyId(oin).oin(oin).build();
    }

    // ── identiteit uit keystore ───────────────────────────────────────────────

    @Test
    void identities_containOinOfKeyEntries_dedupedAndWithoutAliasesOrKeys() throws Exception {
        keystore(Map.of(
            "signing-key", TestPki.client(ca, "signing", OWN),
            "orchestrator-key", TestPki.client(ca, "orchestrator", OWN),
            "other", TestPki.client(ca, "other", OTHER_OWN)));

        OwnIdentitiesResponse response = service.getIdentities();

        assertThat(response.identities()).extracting(OwnIdentitiesResponse.Identity::oin)
            .containsExactly(OWN, OTHER_OWN);
        assertThat(response.keyEntriesWithoutOin()).isZero();
        assertThat(response.toString()).doesNotContain("signing-key", "orchestrator-key", "keystore.p12");
    }

    @Test
    void identities_keyEntryWithoutValidOin_isCountedNotListed() throws Exception {
        keystore(Map.of(
            "no-oin", TestPki.selfSigned("no-oin"),
            "bad-oin", TestPki.client(ca, "bad", "12345"),
            "ok", TestPki.client(ca, "ok", OWN)));

        OwnIdentitiesResponse response = service.getIdentities();

        assertThat(response.identities()).extracting(OwnIdentitiesResponse.Identity::oin).containsExactly(OWN);
        assertThat(response.keyEntriesWithoutOin()).isEqualTo(2);
    }

    @Test
    void identities_trustedCertificateEntriesAreIgnored() throws Exception {
        Path file = dir.resolve("keystore.p12");
        TestPki.write(TestPki.keyStore(Map.of(), Map.of("ca", ca.cert())), file);
        props.setKeystorePath(file.toString());

        assertThat(service.getIdentities().identities()).isEmpty();
    }

    @Test
    void identities_missingOrBrokenKeystore_isEmptyAndNotFatal() throws Exception {
        assertThat(service.getIdentities().identities()).isEmpty(); // niet geconfigureerd

        props.setKeystorePath(dir.resolve("missing.p12").toString());
        assertThat(service.getIdentities().identities()).isEmpty();

        Path corrupt = dir.resolve("corrupt.p12");
        Files.writeString(corrupt, "geen pkcs12");
        props.setKeystorePath(corrupt.toString());
        assertThat(service.getIdentities().identities()).isEmpty();
    }

    @Test
    void identities_reloadWhenKeystoreChanges() throws Exception {
        Path file = keystore(Map.of("a", TestPki.client(ca, "a", OWN)));
        assertThat(service.getIdentities().identities()).extracting(OwnIdentitiesResponse.Identity::oin)
            .containsExactly(OWN);

        keystore(Map.of("a", TestPki.client(ca, "a", OTHER_OWN), "b", TestPki.client(ca, "b", OWN)));
        assertThat(file.toFile().setLastModified(System.currentTimeMillis() + 5_000)).isTrue();

        assertThat(service.getIdentities().identities()).extracting(OwnIdentitiesResponse.Identity::oin)
            .containsExactly(OWN, OTHER_OWN);
    }

    // ── eigen partij in CPA ───────────────────────────────────────────────────

    @Test
    void resolve_oneOwnParty_isOk_inBothPartyOrders() throws Exception {
        keystore(Map.of("k", TestPki.client(ca, "k", OWN)));

        OwnPartyResponse a = service.resolveOwnParty("cpa", List.of(party(OWN), party(PARTNER)));
        OwnPartyResponse b = service.resolveOwnParty("cpa", List.of(party(PARTNER), party(OWN)));

        for (OwnPartyResponse r : List.of(a, b)) {
            assertThat(r.status()).isEqualTo(Status.OK);
            assertThat(r.ownPartyId()).isEqualTo(OWN);
            assertThat(r.partnerPartyIds()).containsExactly(PARTNER);
        }
    }

    @Test
    void resolve_duplicatePartyRowsInCpa_areCollapsed() throws Exception {
        keystore(Map.of("k", TestPki.client(ca, "k", OWN)));

        OwnPartyResponse r = service.resolveOwnParty("cpa",
            List.of(party(OWN), party(OWN), party(PARTNER), party(PARTNER)));

        assertThat(r.status()).isEqualTo(Status.OK);
        assertThat(r.partnerPartyIds()).containsExactly(PARTNER);
    }

    @Test
    void resolve_allPartiesOwn_isLoopback() throws Exception {
        keystore(Map.of("a", TestPki.client(ca, "a", OWN), "b", TestPki.client(ca, "b", OTHER_OWN)));

        OwnPartyResponse r = service.resolveOwnParty("cpa", List.of(party(OWN), party(OTHER_OWN)));

        assertThat(r.status()).isEqualTo(Status.LOOPBACK);
        assertThat(r.ownPartyId()).isEqualTo(OWN);
        assertThat(r.partnerPartyIds()).containsExactly(OTHER_OWN);
    }

    @Test
    void resolve_someButNotAllPartiesOwn_withMoreThanOne_isAmbiguous() throws Exception {
        keystore(Map.of("a", TestPki.client(ca, "a", OWN), "b", TestPki.client(ca, "b", OTHER_OWN)));

        OwnPartyResponse r = service.resolveOwnParty("cpa", List.of(party(OWN), party(OTHER_OWN), party(PARTNER)));

        assertThat(r.status()).isEqualTo(Status.AMBIGUOUS);
        assertThat(r.ownPartyId()).isNull();
    }

    @Test
    void resolve_unknownCases() throws Exception {
        keystore(Map.of("k", TestPki.client(ca, "k", OWN)));

        assertThat(service.resolveOwnParty("cpa", List.of(party(PARTNER), party(OTHER_OWN))).status())
            .as("geen enkele partij is eigen").isEqualTo(Status.UNKNOWN);
        assertThat(service.resolveOwnParty("cpa", List.of()).status())
            .as("CPA zonder partijen (of onbekende CPA)").isEqualTo(Status.UNKNOWN);
        assertThat(service.resolveOwnParty("cpa", List.of(PartyInfoDto.builder().partyId("niet-een-oin").build())).status())
            .as("partij zonder geldig OIN").isEqualTo(Status.UNKNOWN);

        props.setKeystorePath(null);
        OwnPartyResponse noIdentity = service.resolveOwnParty("cpa", List.of(party(OWN), party(PARTNER)));
        assertThat(noIdentity.status()).as("geen eigen identiteit").isEqualTo(Status.UNKNOWN);
        assertThat(noIdentity.message()).isNotBlank();
    }

    // ── verzender-validatie voor ping ─────────────────────────────────────────

    @Test
    void sender_ownOinInCpa_isAccepted() throws Exception {
        keystore(Map.of("k", TestPki.client(ca, "k", OWN)));

        assertThat(service.rejectionReasonForSender(OWN, List.of(party(OWN), party(PARTNER)))).isEmpty();
    }

    @Test
    void sender_partnerOin_isRejected() throws Exception {
        keystore(Map.of("k", TestPki.client(ca, "k", OWN)));

        assertThat(service.rejectionReasonForSender(PARTNER, List.of(party(OWN), party(PARTNER))))
            .hasValueSatisfying(reason -> assertThat(reason).contains("geen eigen OIN"));
    }

    @Test
    void sender_ownOinNotInCpa_isRejected() throws Exception {
        keystore(Map.of("k", TestPki.client(ca, "k", OWN)));

        assertThat(service.rejectionReasonForSender(OWN, List.of(party(PARTNER), party(OTHER_OWN))))
            .hasValueSatisfying(reason -> assertThat(reason).contains("geen partij in deze CPA"));
    }

    @Test
    void sender_withoutIdentityOrWithoutValue_isRejected() throws Exception {
        assertThat(service.rejectionReasonForSender(OWN, List.of(party(OWN)))).isPresent();

        keystore(Map.of("k", TestPki.client(ca, "k", OWN)));
        assertThat(service.rejectionReasonForSender(null, List.of(party(OWN)))).isPresent();
    }

    @Test
    void sender_loopbackCpa_acceptsEitherOwnParty() throws Exception {
        keystore(Map.of("a", TestPki.client(ca, "a", OWN), "b", TestPki.client(ca, "b", OTHER_OWN)));
        List<PartyInfoDto> cpa = List.of(party(OWN), party(OTHER_OWN));

        assertThat(service.rejectionReasonForSender(OWN, cpa)).isEmpty();
        assertThat(service.rejectionReasonForSender(OTHER_OWN, cpa)).isEmpty();
    }
}
