package nl.logius.ebms.cpa.util;

import org.junit.jupiter.api.Test;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URL;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Valideert test-CPA's tegen het officiële OASIS cpp-cpa-2_0.xsd (lokale kopie in test/resources/cpa/xsd). */
class CpaSchemaValidationTest {

    private static Schema schema() throws SAXException {
        URL xsd = CpaSchemaValidationTest.class.getResource("/cpa/xsd/cpp-cpa-2_0.xsd");
        SchemaFactory factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "file,jar:file");
        return factory.newSchema(xsd);
    }

    private static void validate(String resource) throws Exception {
        try (InputStream in = CpaSchemaValidationTest.class.getResourceAsStream(resource)) {
            schema().newValidator().validate(new StreamSource(in));
        }
    }

    @Test
    void bultIlentCpa_isValidAgainstCppa20Schema() throws Exception {
        validate("/cpa/CPA-BULT-ILENT-MAIN-001.xml");
    }

    @Test
    void otherBindingIdAttribute_isRejectedBySchema() {
        String xml = """
            <tp:CollaborationProtocolAgreement xmlns:tp="http://www.oasis-open.org/committees/ebxml-cppa/schema/cpp-cpa-2_0.xsd"
              tp:cpaid="x" tp:version="1.0">
              <tp:Status tp:value="proposed" tp:otherBindingId="y"/>
            </tp:CollaborationProtocolAgreement>
            """;

        assertThatThrownBy(() -> schema().newValidator().validate(new StreamSource(new StringReader(xml))))
            .isInstanceOf(SAXException.class);
    }
}
