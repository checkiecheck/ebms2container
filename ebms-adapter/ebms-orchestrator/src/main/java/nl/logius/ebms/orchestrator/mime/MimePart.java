package nl.logius.ebms.orchestrator.mime;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Eén MIME-deel van een ebMS2-bericht. {@code contentId} is zonder {@code <>}.
 */
public record MimePart(String contentId, String contentType, byte[] content, String fileName) {

    public MimePart(String contentId, String contentType, byte[] content) {
        this(contentId, contentType, content, null);
    }

    /** De inhoud als tekst, met het charset uit het Content-Type (standaard UTF-8). */
    public String text() {
        return new String(content, charset());
    }

    private Charset charset() {
        String charset = MultipartRelated.parameter(contentType, "charset");
        if (charset == null) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(charset.toLowerCase(Locale.ROOT));
        } catch (Exception e) {
            return StandardCharsets.UTF_8;
        }
    }
}
