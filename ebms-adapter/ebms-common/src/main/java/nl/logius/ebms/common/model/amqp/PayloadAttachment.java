package nl.logius.ebms.common.model.amqp;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Bijlage (ebMS2 payload container) van een bericht. De bytes staan in de payload-store;
 * dit object bevat alleen de verwijzing en metadata.
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PayloadAttachment {

    /** MIME Content-ID zonder {@code <>}; bij verzenden gegenereerd als die ontbreekt. */
    private String contentId;

    /** MIME-type van de bijlage (bijv. {@code application/pdf}). */
    private String contentType;

    /** Verwijzing in de payload-store, relatief aan de store-root. */
    private String ref;

    private Long size;

    /** Hex SHA-256 over de ruwe bytes; bij verzenden optioneel (wordt dan gecontroleerd). */
    private String sha256;
    /**
     * Herkenbare bestandsnaam, alleen informatief (beheer/weergave). Uitgaand optioneel: ontbreekt die, dan
     * wordt hij zo mogelijk afgeleid uit de payload. Wordt nooit als pad in de payload-store gebruikt.
     */
    private String fileName;
}
