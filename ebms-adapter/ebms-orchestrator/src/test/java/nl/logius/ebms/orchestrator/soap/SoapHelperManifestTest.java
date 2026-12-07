package nl.logius.ebms.orchestrator.soap;

import jakarta.xml.soap.SOAPElement;
import jakarta.xml.soap.SOAPMessage;
import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.common.model.ebxml.EbxmlMessageHeader;
import nl.logius.ebms.common.model.ebxml.MessageInfo;
import nl.logius.ebms.common.model.ebxml.PartyId;
import nl.logius.ebms.common.model.ebxml.ServiceType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SoapHelperManifestTest {

    private static final String XLINK = "http://www.w3.org/1999/xlink";
    private final SoapHelper soapHelper = new SoapHelper();

    @Test
    void manifest_isInSoapBodyWithOnlyCidReferences() throws Exception {
        SOAPMessage message = soapHelper.buildOutboundSoap(header(), false, List.of("pdf-1@host", "xml 2@host"));

        SOAPElement manifest = (SOAPElement) message.getSOAPBody()
            .getElementsByTagNameNS(SoapHelper.EBXML_MSG_NS, "Manifest").item(0);
        assertThat(manifest).isNotNull();
        assertThat(message.getSOAPHeader().getElementsByTagNameNS(SoapHelper.EBXML_MSG_NS, "Manifest").getLength())
            .isZero();

        var references = manifest.getElementsByTagNameNS(SoapHelper.EBXML_MSG_NS, "Reference");
        assertThat(references.getLength()).isEqualTo(2);
        org.w3c.dom.Element first = (org.w3c.dom.Element) references.item(0);
        assertThat(first.getAttributeNS(XLINK, "type")).isEqualTo("simple");
        assertThat(first.getAttributeNS(XLINK, "href")).isEqualTo("cid:pdf-1@host");
        assertThat(first.getAttributes().getLength()).as("geen andere attributen dan xlink:type/href + xmlns")
            .isLessThanOrEqualTo(3);
        assertThat(((org.w3c.dom.Element) references.item(1)).getAttributeNS(XLINK, "href"))
            .isEqualTo("cid:xml%202@host");
    }

    @Test
    void manifest_roundTripsThroughSerialization() {
        SOAPMessage built = soapHelper.buildOutboundSoap(header(), true, List.of("a@x", "b y@x"));

        SOAPMessage parsed = soapHelper.soapFromString(soapHelper.soapToString(built));

        assertThat(soapHelper.parseManifestContentIds(parsed)).containsExactly("a@x", "b y@x");
    }

    @Test
    void withoutAttachments_noManifestIsWritten() throws Exception {
        SOAPMessage message = soapHelper.buildOutboundSoap(header(), false);

        assertThat(soapHelper.parseManifestContentIds(message)).isEmpty();
        assertThat(message.getSOAPPart().getEnvelope() != null).isTrue();
    }

    @Test
    void parseManifest_rejectsExternalReferences() throws Exception {
        SOAPMessage message = soapHelper.buildOutboundSoap(header(), false, List.of("a@x"));
        SOAPElement reference = (SOAPElement) message.getSOAPBody()
            .getElementsByTagNameNS(SoapHelper.EBXML_MSG_NS, "Reference").item(0);
        reference.setAttributeNS(XLINK, "xlink:href", "https://evil.example/payload");

        assertThatThrownBy(() -> soapHelper.parseManifestContentIds(message))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("MimeProblem"));
    }

    private EbxmlMessageHeader header() {
        return EbxmlMessageHeader.builder()
            .cpaId("cpa").conversationId("conv")
            .from(List.of(PartyId.builder().value("00000000000000000001").build()))
            .to(List.of(PartyId.builder().value("00000000000000000002").build()))
            .service(ServiceType.builder().value("urn:svc").build()).action("Act")
            .messageInfo(MessageInfo.builder().messageId("m-1").timestamp(Instant.now()).build())
            .build();
    }
}
