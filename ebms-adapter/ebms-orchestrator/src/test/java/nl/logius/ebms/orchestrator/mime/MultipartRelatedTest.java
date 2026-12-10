package nl.logius.ebms.orchestrator.mime;

import nl.logius.ebms.common.exception.EbmsException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MultipartRelatedTest {

    private static final String ENVELOPE = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Envelope>caf\u00e9</Envelope>";

    @Test
    void parse_readsFileNameFromContentDispositionOrContentTypeName() {
        String body = "--b\r\nContent-Type: text/xml\r\nContent-ID: <root@t>\r\n\r\n<a/>\r\n"
            + "--b\r\nContent-Type: application/pdf\r\nContent-ID: <p1@t>\r\n"
            + "Content-Disposition: attachment; filename=\"../rapport.pdf\"\r\n\r\nPDF\r\n"
            + "--b\r\nContent-Type: application/xml; name=\"data.xbrl\"\r\nContent-ID: <p2@t>\r\n\r\nX\r\n"
            + "--b\r\nContent-Type: application/octet-stream\r\nContent-ID: <p3@t>\r\n\r\nY\r\n--b--\r\n";

        MultipartRelated.Parsed parsed = MultipartRelated.parse(body.getBytes(StandardCharsets.ISO_8859_1),
            "multipart/related; type=\"text/xml\"; boundary=\"b\"; start=\"<root@t>\"");

        assertThat(parsed.attachments()).extracting(MimePart::fileName)
            .containsExactly("rapport.pdf", "data.xbrl", null);
    }

    @Test
    void write_producesEbmsConformantPackage() {
        MultipartRelated.Package pkg = MultipartRelated.write(ENVELOPE, "root@test",
            List.of(new MimePart("pdf-1@test", "application/pdf", new byte[] {1, 2, 3})));

        String contentType = pkg.contentType();
        assertThat(contentType).startsWith("multipart/related;");
        assertThat(MultipartRelated.parameter(contentType, "type")).isEqualTo("text/xml");
        assertThat(MultipartRelated.parameter(contentType, "start")).isEqualTo("<root@test>");
        assertThat(MultipartRelated.parameter(contentType, "boundary")).isNotBlank();

        String wire = new String(pkg.body(), StandardCharsets.ISO_8859_1);
        assertThat(wire).contains("Content-Type: text/xml; charset=UTF-8", "Content-ID: <root@test>",
            "Content-Type: application/pdf", "Content-ID: <pdf-1@test>");
        assertThat(wire.toLowerCase()).doesNotContain("content-transfer-encoding");
    }

    @Test
    void roundTrip_keepsBinaryPayloadBytesIntact() {
        byte[] binary = new byte[3 * 1024 * 1024];
        new Random(42).nextBytes(binary);
        // Lastig: CRLF en boundary-achtige reeksen in de data
        byte[] tricky = "\r\n--not-the-boundary\r\n\r\n\n--\r".getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(tricky, 0, binary, 100, tricky.length);

        MultipartRelated.Package pkg = MultipartRelated.write(ENVELOPE, "root@test", List.of(
            new MimePart("a@test", "application/pdf", binary),
            new MimePart("b@test", "text/plain", "hello".getBytes(StandardCharsets.UTF_8))));

        MultipartRelated.Parsed parsed = MultipartRelated.parse(pkg.body(), pkg.contentType());

        assertThat(parsed.root().text()).isEqualTo(ENVELOPE);
        assertThat(parsed.attachments()).hasSize(2);
        assertThat(parsed.attachments().get(0).contentId()).isEqualTo("a@test");
        assertThat(parsed.attachments().get(0).contentType()).isEqualTo("application/pdf");
        assertThat(parsed.attachments().get(0).content()).isEqualTo(binary);
        assertThat(parsed.attachments().get(1).content()).isEqualTo("hello".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void roundTrip_payloadEndingInLineBreaksIsNotTruncated() {
        byte[] payload = "data\r\n".getBytes(StandardCharsets.ISO_8859_1);
        MultipartRelated.Package pkg = MultipartRelated.write(ENVELOPE, "root@test",
            List.of(new MimePart("a@test", "application/octet-stream", payload)));

        assertThat(MultipartRelated.parse(pkg.body(), pkg.contentType()).attachments().get(0).content())
            .isEqualTo(payload);
    }

    @Test
    void parse_acceptsLfOnlyLineEndingsAndFirstPartAsRootWithoutStart() {
        String body = "--B\nContent-Type: text/xml\nContent-ID: <r>\n\n<x/>\n--B\nContent-Type: text/plain\n"
            + "Content-ID: <p>\n\nabc\n--B--\n";

        MultipartRelated.Parsed parsed = MultipartRelated.parse(
            body.getBytes(StandardCharsets.ISO_8859_1), "multipart/related; boundary=B");

        assertThat(parsed.root().text()).isEqualTo("<x/>");
        assertThat(parsed.attachments()).singleElement().satisfies(part -> {
            assertThat(part.contentId()).isEqualTo("p");
            assertThat(new String(part.content(), StandardCharsets.ISO_8859_1)).isEqualTo("abc");
        });
    }

    @Test
    void parse_decodesBase64PartsLeniently() {
        String body = "--B\r\nContent-Type: text/xml\r\nContent-ID: <r>\r\n\r\n<x/>\r\n--B\r\n"
            + "Content-Type: application/pdf\r\nContent-ID: <p>\r\nContent-Transfer-Encoding: base64\r\n\r\n"
            + "AQID\r\n--B--\r\n";

        MultipartRelated.Parsed parsed = MultipartRelated.parse(
            body.getBytes(StandardCharsets.ISO_8859_1), "multipart/related; boundary=\"B\"; start=\"<r>\"");

        assertThat(parsed.attachments().get(0).content()).containsExactly(1, 2, 3);
    }

    @Test
    void parse_honoursStartParameterForTheRootPart() {
        String body = "--B\r\nContent-Type: text/plain\r\nContent-ID: <p>\r\n\r\nabc\r\n--B\r\n"
            + "Content-Type: text/xml\r\nContent-ID: <r>\r\n\r\n<x/>\r\n--B--\r\n";

        MultipartRelated.Parsed parsed = MultipartRelated.parse(
            body.getBytes(StandardCharsets.ISO_8859_1), "multipart/related; boundary=B; start=\"<r>\"");

        assertThat(parsed.root().contentId()).isEqualTo("r");
        assertThat(parsed.attachments()).extracting(MimePart::contentId).containsExactly("p");
    }

    @Test
    void parse_rejectsBrokenStructures() {
        assertMimeProblem("--B\r\nContent-Type: text/xml\r\n\r\n<x/>\r\n", "multipart/related; boundary=B"); // geen sluit-boundary
        assertMimeProblem("--B\r\nContent-Type: text/xml\r\n\r\n<x/>\r\n--B--\r\n", "multipart/related"); // geen boundary
        assertMimeProblem("--B\r\nContent-Type: text/plain\r\n\r\nabc\r\n--B--\r\n", "multipart/related; boundary=B"); // root geen xml
        assertMimeProblem("--B\r\nContent-Type: text/xml\r\n\r\n<x/>\r\n--B\r\nContent-Type: text/plain\r\n\r\nabc\r\n--B--\r\n",
            "multipart/related; boundary=B"); // bijlage zonder Content-ID
        assertMimeProblem("--B\r\nContent-Type: text/xml\r\nContent-ID: <r>\r\n\r\n<x/>\r\n--B--\r\n",
            "multipart/related; boundary=B; start=\"<ontbreekt>\"");
        assertMimeProblem("--B\r\nContent-Type: text/xml\r\n\r\n<x/>\r\n--B\r\nContent-Type: text/plain\r\n"
            + "Content-ID: <p>\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\nabc\r\n--B--\r\n",
            "multipart/related; boundary=B");
    }

    @Test
    void isMultipartRelated_detectsContentType() {
        assertThat(MultipartRelated.isMultipartRelated("Multipart/Related; boundary=x")).isTrue();
        assertThat(MultipartRelated.isMultipartRelated("text/xml; charset=UTF-8")).isFalse();
        assertThat(MultipartRelated.isMultipartRelated(null)).isFalse();
    }

    private void assertMimeProblem(String body, String contentType) {
        assertThatThrownBy(() -> MultipartRelated.parse(body.getBytes(StandardCharsets.ISO_8859_1), contentType))
            .isInstanceOf(EbmsException.class)
            .satisfies(e -> assertThat(((EbmsException) e).getErrorCode()).isEqualTo("MimeProblem"));
    }
}
