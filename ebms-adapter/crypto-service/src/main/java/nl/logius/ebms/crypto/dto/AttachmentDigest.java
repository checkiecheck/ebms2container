package nl.logius.ebms.crypto.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Vooraf berekende digest van een bijlage (MIME-deel). De crypto-service ontvangt nooit de bytes zelf:
 * hij neemt een {@code ds:Reference URI="cid:<contentId>"} met deze digest op in de handtekening.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class AttachmentDigest {

    /** Content-ID van het MIME-deel, zonder {@code <>} en zonder {@code cid:}. */
    @NotBlank(message = "contentId mag niet leeg zijn")
    private String contentId;

    /** Base64 van de digest over de ruwe bytes van het MIME-deel, met hetzelfde algoritme als de handtekening. */
    @NotBlank(message = "digestValue mag niet leeg zijn")
    private String digestValue;
}
