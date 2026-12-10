package nl.logius.ebms.orchestrator.mime;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;

/**
 * Herkenbare bestandsnamen voor bijlagen. Uitsluitend voor weergave en beheer: de namen worden nooit
 * als pad gebruikt (de payload-store kent eigen, ondoorzichtige namen).
 */
public final class AttachmentNames {

    private static final int MAX_LENGTH = 255;
    /** Zoek alleen in het begin; bij Digipoort staat {@code bestandsnaam} vóór de (grote) base64-inhoud. */
    private static final int MAX_ELEMENTS = 200;

    private AttachmentNames() {
    }

    /** Verwijdert paden en stuurtekens en kapt af op 255 tekens; {@code null} als er niets overblijft. */
    public static String sanitize(String name) {
        if (name == null) {
            return null;
        }
        String clean = name.replaceAll("\\p{Cntrl}", "");
        int slash = Math.max(clean.lastIndexOf('/'), clean.lastIndexOf('\\'));
        if (slash >= 0) {
            clean = clean.substring(slash + 1);
        }
        clean = clean.trim();
        if (clean.isEmpty() || clean.equals(".") || clean.equals("..")) {
            return null;
        }
        return clean.length() > MAX_LENGTH ? clean.substring(0, MAX_LENGTH) : clean;
    }

    /**
     * Leidt de naam af uit een XML-payload met een {@code <bestandsnaam>}-element (Digipoort
     * {@code afleverRequest}/{@code aanleverRequest}). Geeft {@code null} bij niet-XML, een ander
     * berichttype of een onleesbaar document; nooit een fout.
     */
    public static String fromXmlPayload(String contentType, byte[] content) {
        if (content == null || content.length == 0 || !isXml(contentType)) {
            return null;
        }
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try {
            XMLStreamReader reader = factory.createXMLStreamReader(new ByteArrayInputStream(content));
            try {
                int elements = 0;
                while (reader.hasNext() && elements < MAX_ELEMENTS) {
                    if (reader.next() == XMLStreamConstants.START_ELEMENT) {
                        elements++;
                        if ("bestandsnaam".equals(reader.getLocalName())) {
                            return sanitize(reader.getElementText());
                        }
                    }
                }
            } finally {
                reader.close();
            }
        } catch (Exception e) {
            return null;
        }
        return null;
    }

    private static boolean isXml(String contentType) {
        if (contentType == null) {
            return false;
        }
        String type = contentType.split(";", 2)[0].trim().toLowerCase();
        return type.equals("text/xml") || type.equals("application/xml") || type.endsWith("+xml");
    }
}
