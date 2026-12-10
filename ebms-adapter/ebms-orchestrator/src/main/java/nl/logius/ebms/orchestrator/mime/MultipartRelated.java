package nl.logius.ebms.orchestrator.mime;

import nl.logius.ebms.common.exception.EbmsException;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Schrijft en leest {@code multipart/related} ebMS2-berichten (SOAP with Attachments).
 *
 * <p>Het eerste deel (header container) is de SOAP-envelop als {@code text/xml; charset=UTF-8}; elk
 * volgend deel is een payload container met eigen {@code Content-ID}. Digikoppeling schrijft voor
 * dat er géén Content-Transfer-Encoding wordt gebruikt: de bytes gaan binair over de lijn.
 */
public final class MultipartRelated {

    public static final String ROOT_CONTENT_TYPE = "text/xml; charset=UTF-8";
    private static final String ERROR_CODE = "MimeProblem";
    private static final byte[] CRLF = {'\r', '\n'};

    /** Het te versturen bericht: HTTP-body plus de bijbehorende Content-Type-header. */
    public record Package(byte[] body, String contentType) {
    }

    /** Resultaat van het parsen: de envelop (root) en de overige delen in volgorde. */
    public record Parsed(MimePart root, List<MimePart> attachments) {
    }

    private MultipartRelated() {
    }

    public static boolean isMultipartRelated(String contentType) {
        return contentType != null && contentType.trim().toLowerCase(Locale.ROOT).startsWith("multipart/related");
    }

    // ── Schrijven ─────────────────────────────────────────────────────────────

    public static Package write(String envelopeXml, String rootContentId, List<MimePart> parts) {
        String boundary = "----=_ebms_" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writePart(out, boundary, ROOT_CONTENT_TYPE, rootContentId, envelopeXml.getBytes(StandardCharsets.UTF_8));
        for (MimePart part : parts) {
            writePart(out, boundary, part.contentType(), part.contentId(), part.content());
        }
        out.writeBytes(("--" + boundary + "--").getBytes(StandardCharsets.ISO_8859_1));
        out.writeBytes(CRLF);
        String contentType = "multipart/related; type=\"text/xml\"; boundary=\"" + boundary
            + "\"; start=\"<" + rootContentId + ">\"";
        return new Package(out.toByteArray(), contentType);
    }

    private static void writePart(ByteArrayOutputStream out, String boundary, String contentType,
                                  String contentId, byte[] content) {
        String headers = "--" + boundary + "\r\n"
            + "Content-Type: " + contentType + "\r\n"
            + "Content-ID: <" + contentId + ">\r\n"
            + "\r\n";
        out.writeBytes(headers.getBytes(StandardCharsets.ISO_8859_1));
        out.writeBytes(content);
        out.writeBytes(CRLF);
    }

    // ── Lezen ─────────────────────────────────────────────────────────────────

    public static Parsed parse(byte[] body, String contentType) {
        String boundary = parameter(contentType, "boundary");
        if (boundary == null || boundary.isBlank()) {
            throw mimeProblem("multipart/related zonder boundary-parameter");
        }
        byte[] delimiter = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);

        List<MimePart> parts = new ArrayList<>();
        int position = indexOfDelimiter(body, delimiter, 0);
        boolean closed = false;
        while (position >= 0) {
            int afterDelimiter = position + delimiter.length;
            if (startsWith(body, afterDelimiter, "--")) {
                closed = true;
                break;
            }
            int lineEnd = indexOf(body, (byte) '\n', afterDelimiter);
            if (lineEnd < 0) {
                break;
            }
            int partStart = lineEnd + 1;
            int next = indexOfDelimiter(body, delimiter, partStart);
            if (next < 0) {
                break;
            }
            parts.add(parsePart(body, partStart, trimLineBreak(body, partStart, next)));
            position = next;
        }
        if (!closed) {
            throw mimeProblem("multipart/related zonder afsluitende boundary");
        }
        if (parts.isEmpty()) {
            throw mimeProblem("multipart/related zonder delen");
        }

        String start = stripBrackets(parameter(contentType, "start"));
        MimePart root = null;
        if (start != null) {
            for (MimePart part : parts) {
                if (start.equals(part.contentId())) {
                    root = part;
                    break;
                }
            }
            if (root == null) {
                throw mimeProblem("root-deel (start=" + start + ") niet gevonden");
            }
        } else {
            root = parts.get(0);
        }
        if (root.contentType() == null || !root.contentType().toLowerCase(Locale.ROOT).contains("xml")) {
            throw mimeProblem("root-deel is geen XML: " + root.contentType());
        }

        List<MimePart> attachments = new ArrayList<>(parts);
        attachments.remove(root);
        for (MimePart attachment : attachments) {
            if (attachment.contentId() == null || attachment.contentId().isBlank()) {
                throw mimeProblem("bijlage zonder Content-ID kan niet worden gerefereerd");
            }
        }
        return new Parsed(root, attachments);
    }

    private static MimePart parsePart(byte[] body, int start, int end) {
        int headerEnd = -1;
        int bodyStart = -1;
        for (int i = start; i < end; i++) {
            if (body[i] == '\n') {
                if (i + 1 < end && body[i + 1] == '\n') {
                    headerEnd = i;
                    bodyStart = i + 2;
                    break;
                }
                if (i + 2 < end && body[i + 1] == '\r' && body[i + 2] == '\n') {
                    headerEnd = i;
                    bodyStart = i + 3;
                    break;
                }
            }
        }
        if (headerEnd < 0) {
            // Deel zonder headers: begint direct met een lege regel
            if (end > start && body[start] == '\n') {
                headerEnd = start;
                bodyStart = start + 1;
            } else if (end > start + 1 && body[start] == '\r' && body[start + 1] == '\n') {
                headerEnd = start;
                bodyStart = start + 2;
            } else {
                throw mimeProblem("MIME-deel zonder lege regel na de headers");
            }
        }

        String headers = new String(body, start, Math.max(0, headerEnd - start), StandardCharsets.ISO_8859_1);
        String contentId = null;
        String contentType = null;
        String encoding = null;
        String disposition = null;
        for (String line : unfold(headers)) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            switch (name) {
                case "content-id" -> contentId = stripBrackets(value);
                case "content-type" -> contentType = value;
                case "content-transfer-encoding" -> encoding = value.toLowerCase(Locale.ROOT);
                case "content-disposition" -> disposition = value;
                default -> { }
            }
        }

        byte[] content = new byte[end - bodyStart];
        System.arraycopy(body, bodyStart, content, 0, content.length);
        if (encoding != null && !encoding.equals("binary") && !encoding.equals("8bit") && !encoding.equals("7bit")) {
            if (encoding.equals("base64")) {
                content = Base64.getMimeDecoder().decode(content);
            } else {
                throw mimeProblem("Content-Transfer-Encoding niet ondersteund: " + encoding);
            }
        }
        String fileName = parameter(disposition, "filename");
        if (fileName == null) {
            fileName = parameter(contentType, "name");
        }
        return new MimePart(contentId, contentType == null ? "application/octet-stream" : contentType, content,
            AttachmentNames.sanitize(fileName));
    }

    private static List<String> unfold(String headers) {
        List<String> lines = new ArrayList<>();
        for (String raw : headers.split("\r?\n")) {
            if (!lines.isEmpty() && (raw.startsWith(" ") || raw.startsWith("\t"))) {
                lines.set(lines.size() - 1, lines.get(lines.size() - 1) + " " + raw.trim());
            } else if (!raw.isEmpty()) {
                lines.add(raw);
            }
        }
        return lines;
    }

    /** Verwijdert het regeleinde (CRLF of LF) dat bij de volgende delimiter hoort. */
    private static int trimLineBreak(byte[] body, int start, int next) {
        int end = next;
        if (end > start && body[end - 1] == '\n') {
            end--;
            if (end > start && body[end - 1] == '\r') {
                end--;
            }
        }
        return end;
    }

    /** Zoekt een delimiter die aan het begin van een regel staat. */
    private static int indexOfDelimiter(byte[] body, byte[] delimiter, int from) {
        for (int i = Math.max(from, 0); i <= body.length - delimiter.length; i++) {
            if (body[i] == '-' && (i == 0 || body[i - 1] == '\n') && matches(body, i, delimiter)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean matches(byte[] body, int offset, byte[] pattern) {
        for (int j = 0; j < pattern.length; j++) {
            if (body[offset + j] != pattern[j]) {
                return false;
            }
        }
        return true;
    }

    private static boolean startsWith(byte[] body, int offset, String text) {
        byte[] pattern = text.getBytes(StandardCharsets.ISO_8859_1);
        return offset + pattern.length <= body.length && matches(body, offset, pattern);
    }

    private static int indexOf(byte[] body, byte value, int from) {
        for (int i = from; i < body.length; i++) {
            if (body[i] == value) {
                return i;
            }
        }
        return -1;
    }

    // ── Header-parameters ─────────────────────────────────────────────────────

    /** Waarde van een parameter uit een Content-Type-achtige header, zonder aanhalingstekens. */
    public static String parameter(String headerValue, String name) {
        if (headerValue == null) {
            return null;
        }
        String[] segments = headerValue.split(";");
        for (int i = 1; i < segments.length; i++) {
            String segment = segments[i].trim();
            int equals = segment.indexOf('=');
            if (equals > 0 && segment.substring(0, equals).trim().equalsIgnoreCase(name)) {
                String value = segment.substring(equals + 1).trim();
                if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length() - 1);
                }
                return value;
            }
        }
        return null;
    }

    public static String stripBrackets(String contentId) {
        if (contentId == null) {
            return null;
        }
        String value = contentId.trim();
        if (value.startsWith("<") && value.endsWith(">") && value.length() >= 2) {
            value = value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static EbmsException mimeProblem(String message) {
        return new EbmsException(ERROR_CODE, message);
    }
}
