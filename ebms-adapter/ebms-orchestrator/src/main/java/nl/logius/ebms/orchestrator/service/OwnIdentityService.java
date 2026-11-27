package nl.logius.ebms.orchestrator.service;

import lombok.extern.slf4j.Slf4j;
import nl.logius.ebms.common.model.cpa.PartyInfoDto;
import nl.logius.ebms.common.util.OinValidator;
import nl.logius.ebms.orchestrator.dto.OwnIdentitiesResponse;
import nl.logius.ebms.orchestrator.dto.OwnPartyResponse;
import nl.logius.ebms.orchestrator.dto.OwnPartyResponse.Status;
import nl.logius.ebms.orchestrator.soap.EbmsOutboundSSLProperties;
import org.springframework.stereotype.Service;

import java.io.File;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Bepaalt de eigen identiteit (OIN's) uit de publieke certificaten van de key-entries in de
 * reeds gemounte client-keystore, en vertaalt die naar "welke partij in een CPA zijn wij".
 *
 * <p>Er worden uitsluitend publieke gegevens gelezen en bewaard (OIN, subject, geldigheid);
 * private keys en aliassen worden niet vastgehouden. De keystore wordt lazy geladen en opnieuw
 * ingelezen als bestandsdatum of -grootte wijzigt. Een ontbrekende of onleesbare keystore is niet
 * fataal: de identiteit is dan leeg en {@link #resolveOwnParty} geeft {@code UNKNOWN}.
 */
@Service
@Slf4j
public class OwnIdentityService {

    private final EbmsOutboundSSLProperties props;
    private Snapshot snapshot;

    public OwnIdentityService(EbmsOutboundSSLProperties props) {
        this.props = props;
    }

    public OwnIdentitiesResponse getIdentities() {
        Snapshot current = current();
        return new OwnIdentitiesResponse(current.identities(), current.keyEntriesWithoutOin());
    }

    /** Matcht de partijen van een CPA op de eigen OIN's. Alleen partijen met geldig OIN doen mee. */
    public OwnPartyResponse resolveOwnParty(String cpaId, List<PartyInfoDto> parties) {
        Set<String> ownOins = new LinkedHashSet<>();
        current().identities().forEach(identity -> ownOins.add(identity.oin()));

        Map<String, Boolean> ownByPartyId = new LinkedHashMap<>();
        for (PartyInfoDto party : parties == null ? List.<PartyInfoDto>of() : parties) {
            String oin = party.getOin();
            if (oin != null && OinValidator.isValid(oin)) {
                ownByPartyId.putIfAbsent(oin, ownOins.contains(oin));
            }
        }

        List<String> own = new ArrayList<>();
        List<String> others = new ArrayList<>();
        ownByPartyId.forEach((partyId, isOwn) -> (isOwn ? own : others).add(partyId));

        if (ownOins.isEmpty()) {
            return unknown(cpaId, "Geen eigen identiteit beschikbaar: de keystore bevat geen key-entry "
                + "met een geldig OIN in het subject (serialNumber)");
        }
        if (ownByPartyId.isEmpty()) {
            return unknown(cpaId, "De CPA bevat geen partijen met een geldig OIN");
        }
        if (own.isEmpty()) {
            return unknown(cpaId, "Geen van de CPA-partijen komt overeen met een eigen OIN");
        }
        if (others.isEmpty()) {
            return new OwnPartyResponse(cpaId, Status.LOOPBACK, own.get(0),
                List.copyOf(own.subList(1, own.size())), "Alle partijen in de CPA zijn eigen; richting is niet relevant");
        }
        if (own.size() > 1) {
            return new OwnPartyResponse(cpaId, Status.AMBIGUOUS, null, List.copyOf(others),
                "Meerdere (maar niet alle) CPA-partijen zijn eigen: " + own);
        }
        return new OwnPartyResponse(cpaId, Status.OK, own.get(0), List.copyOf(others), null);
    }

    /**
     * Controleert of {@code fromPartyId} als verzender mag worden gebruikt: het moet een eigen OIN zijn
     * én een partij in de opgegeven CPA.
     *
     * @return de reden van afwijzing, of leeg als de verzender geldig is
     */
    public Optional<String> rejectionReasonForSender(String fromPartyId, List<PartyInfoDto> cpaParties) {
        Set<String> ownOins = new LinkedHashSet<>();
        current().identities().forEach(identity -> ownOins.add(identity.oin()));

        if (ownOins.isEmpty()) {
            return Optional.of("Geen eigen identiteit beschikbaar: de keystore bevat geen key-entry "
                + "met een geldig OIN in het subject (serialNumber)");
        }
        if (fromPartyId == null || !ownOins.contains(fromPartyId.trim())) {
            return Optional.of("fromPartyId " + fromPartyId + " is geen eigen OIN");
        }
        boolean inCpa = cpaParties != null && cpaParties.stream()
            .anyMatch(party -> fromPartyId.trim().equals(party.getOin()));
        if (!inCpa) {
            return Optional.of("fromPartyId " + fromPartyId + " is geen partij in deze CPA");
        }
        return Optional.empty();
    }

    private static OwnPartyResponse unknown(String cpaId, String message) {
        return new OwnPartyResponse(cpaId, Status.UNKNOWN, null, List.of(), message);
    }

    // ── Keystore laden ────────────────────────────────────────────────────────

    private synchronized Snapshot current() {
        String path = props.getKeystorePath();
        String signature = (path == null || path.isBlank()) ? "" : path + ":" + new File(path).lastModified()
            + ":" + new File(path).length();
        if (snapshot == null || !snapshot.signature().equals(signature)) {
            snapshot = load(signature);
        }
        return snapshot;
    }

    private Snapshot load(String signature) {
        String path = props.getKeystorePath();
        String password = props.getKeystorePassword();
        if (path == null || path.isBlank() || password == null || password.isBlank()) {
            log.warn("[IDENTITY] Geen client-keystore geconfigureerd; eigen identiteit is leeg");
            return new Snapshot(signature, List.of(), 0);
        }
        try {
            KeyStore keystore = KeyStore.getInstance(new File(path), password.toCharArray());
            Map<String, OwnIdentitiesResponse.Identity> byOin = new LinkedHashMap<>();
            int withoutOin = 0;
            for (String alias : Collections.list(keystore.aliases())) {
                if (!keystore.isKeyEntry(alias) || !(keystore.getCertificate(alias) instanceof X509Certificate cert)) {
                    continue;
                }
                String oin = CertificateOin.fromSubject(cert);
                if (!OinValidator.isValid(oin)) {
                    withoutOin++;
                    continue;
                }
                OwnIdentitiesResponse.Identity identity = new OwnIdentitiesResponse.Identity(oin,
                    cert.getSubjectX500Principal().getName(), cert.getNotBefore().toInstant(),
                    cert.getNotAfter().toInstant());
                byOin.merge(oin, identity, (a, b) -> a.validUntil().isAfter(b.validUntil()) ? a : b);
            }
            List<OwnIdentitiesResponse.Identity> identities = byOin.values().stream()
                .sorted(Comparator.comparing(OwnIdentitiesResponse.Identity::oin)).toList();
            log.info("[IDENTITY] Eigen identiteit geladen: oins={} keyEntriesZonderOin={}",
                identities.stream().map(OwnIdentitiesResponse.Identity::oin).toList(), withoutOin);
            if (identities.isEmpty()) {
                log.warn("[IDENTITY] Geen key-entry met geldig OIN in subject (serialNumber): "
                    + "ping en richtingbepaling zijn niet mogelijk");
            }
            return new Snapshot(signature, identities, withoutOin);
        } catch (Exception e) {
            log.warn("[IDENTITY] Client-keystore kon niet worden gelezen; eigen identiteit is leeg: {}",
                e.getMessage());
            return new Snapshot(signature, List.of(), 0);
        }
    }

    private record Snapshot(String signature, List<OwnIdentitiesResponse.Identity> identities,
                            int keyEntriesWithoutOin) {
    }
}
