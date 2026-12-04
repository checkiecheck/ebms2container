package nl.logius.ebms.orchestrator.service;

import nl.logius.ebms.common.model.cpa.DeliveryChannelDto;
import nl.logius.ebms.common.model.cpa.OutboundRouteDto;
import nl.logius.ebms.common.model.ebxml.EbxmlProfile;

/**
 * Eén bron voor de vraag "moet het bericht (en dus de ACK erop) ondertekend zijn?". Wordt gebruikt
 * bij verzenden (ondertekenen) én bij ontvangst van een ACK (ondertekening afdwingen), zodat beide
 * kanten dezelfde CPA-beslissing nemen.
 */
public final class CpaSignaturePolicy {

    private CpaSignaturePolicy() {
    }

    public static boolean requiresSignature(OutboundRouteDto route) {
        if (route == null) {
            return false;
        }
        if (route.isSignatureRequired()) {
            return true;
        }
        DeliveryChannelDto channel = route.getChannel();
        return channel != null && channel.getDkProfile() != null
            && EbxmlProfile.fromCode(channel.getDkProfile()).requiresSigning();
    }
}
