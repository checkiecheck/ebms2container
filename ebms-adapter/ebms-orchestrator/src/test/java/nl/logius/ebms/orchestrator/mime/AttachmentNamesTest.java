package nl.logius.ebms.orchestrator.mime;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class AttachmentNamesTest {

    @Test
    void sanitize_stripsPathsAndControlCharacters() {
        assertThat(AttachmentNames.sanitize("rapport.xbrl")).isEqualTo("rapport.xbrl");
        assertThat(AttachmentNames.sanitize("../../etc/passwd")).isEqualTo("passwd");
        assertThat(AttachmentNames.sanitize("C:\\temp\\a.pdf")).isEqualTo("a.pdf");
        assertThat(AttachmentNames.sanitize("a\r\nb.txt")).isEqualTo("ab.txt");
        assertThat(AttachmentNames.sanitize("..")).isNull();
        assertThat(AttachmentNames.sanitize("  ")).isNull();
        assertThat(AttachmentNames.sanitize(null)).isNull();
        assertThat(AttachmentNames.sanitize("x".repeat(400))).hasSize(255);
    }

    @Test
    void fromXmlPayload_readsBestandsnaamWithoutReadingTheLargeContent() {
        String xml = "<?xml version=\"1.0\"?><afleverRequest xmlns=\"http://logius.nl/digipoort/koppelvlakservices/1.2/\">"
            + "<kenmerk>k</kenmerk><berichtInhoud><mimeType>application/xml</mimeType>"
            + "<bestandsnaam>18014093-20261207155114.xbrl</bestandsnaam><inhoud>"
            + "A".repeat(1_000_000) + "</inhoud></berichtInhoud></afleverRequest>";

        assertThat(AttachmentNames.fromXmlPayload("text/xml; charset=UTF-8", xml.getBytes(StandardCharsets.UTF_8)))
            .isEqualTo("18014093-20261207155114.xbrl");
    }

    @Test
    void fromXmlPayload_returnsNullForOtherContentInvalidXmlAndDtds() {
        byte[] xml = "<a><bestandsnaam>x.txt</bestandsnaam></a>".getBytes(StandardCharsets.UTF_8);
        assertThat(AttachmentNames.fromXmlPayload("application/pdf", xml)).isNull();
        assertThat(AttachmentNames.fromXmlPayload("text/xml", "geen xml".getBytes(StandardCharsets.UTF_8))).isNull();
        assertThat(AttachmentNames.fromXmlPayload("text/xml", "<a><b/></a>".getBytes(StandardCharsets.UTF_8))).isNull();
        assertThat(AttachmentNames.fromXmlPayload("text/xml",
            "<!DOCTYPE a [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><a><bestandsnaam>&e;</bestandsnaam></a>"
                .getBytes(StandardCharsets.UTF_8))).isNull();
    }
}
