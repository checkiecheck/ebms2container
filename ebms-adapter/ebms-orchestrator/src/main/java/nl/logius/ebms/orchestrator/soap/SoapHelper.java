package nl.logius.ebms.orchestrator.soap;

import jakarta.xml.soap.*;
import lombok.extern.slf4j.Slf4j;
import nl.logius.ebms.common.model.ebxml.*;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.time.Instant;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Helper voor het parseren van ebXML SOAP-berichten en het construeren van
 * ebMS2-conforme SOAP-responses (ACK, Pong, Error).
 *
 * <p>Namespace: {@code http://www.oasis-open.org/committees/ebxml-msg/schema/msg-header-2_0.xsd}
 */
@Component
@Slf4j
public class SoapHelper {

    public static final String EBXML_MSG_NS  =
        "http://www.oasis-open.org/committees/ebxml-msg/schema/msg-header-2_0.xsd";
    public static final String SOAP_ENV_NS   =
        "http://schemas.xmlsoap.org/soap/envelope/";
    public static final String EBXML_PING_SERVICE =
        "urn:oasis:names:tc:ebxml-msg:service";

    private static final String XML_DSIG_NS = "http://www.w3.org/2000/09/xmldsig#";
    private static final String XLINK_NS = "http://www.w3.org/1999/xlink";
    private static final String XML_ENC_NS  = "http://www.w3.org/2001/04/xmlenc#";

    // ── MessageHeader parser ───────────────────────────────────────────────

    /**
     * Parseert het ebXML MessageHeader element uit de SOAP-header naar een intern DTO.
     *
     * @param soapHeader de SOAP-header
     * @return {@link EbxmlMessageHeader} of null als het element ontbreekt
     */
    public EbxmlMessageHeader parseMessageHeader(SOAPHeader soapHeader) throws SOAPException {
        NodeList elements = soapHeader.getElementsByTagNameNS(EBXML_MSG_NS, "MessageHeader");
        if (elements.getLength() == 0) {
            log.warn("Geen MessageHeader gevonden in SOAP-header");
            return null;
        }
        Element mh = (Element) elements.item(0);

        return EbxmlMessageHeader.builder()
            .cpaId(getChildText(mh, "CPAId"))
            .conversationId(getChildText(mh, "ConversationId"))
            .from(parsePartyIds(mh, "From"))
            .fromRole(getChildText(getChild(mh, "From"), "Role"))
            .to(parsePartyIds(mh, "To"))
            .toRole(getChildText(getChild(mh, "To"), "Role"))
            .service(parseService(mh))
            .action(getChildText(mh, "Action"))
            .messageInfo(parseMessageInfo(mh))
            .ackRequested(parseAckRequested(soapHeader))
            .build();
    }

    // ── Crypto detectie (inbound) ─────────────────────────────────────────────

    /**
     * Detecteert of het SOAP-bericht een XML-DSig {@code ds:Signature} element bevat.
     * Gebruikt door {@code OrchestratorService} om te bepalen of handtekeningverificatie vereist is.
     */
    public boolean hasSignature(SOAPMessage message) {
        try {
            SOAPHeader header = message.getSOAPHeader();
            if (header != null &&
                header.getElementsByTagNameNS(XML_DSIG_NS, "Signature").getLength() > 0) {
                return true;
            }
            SOAPBody body = message.getSOAPBody();
            return body != null &&
                body.getElementsByTagNameNS(XML_DSIG_NS, "Signature").getLength() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Detecteert of de SOAP-body versleuteld is (XML-Enc {@code xenc:EncryptedData}).
     * Gebruikt door {@code OrchestratorService} om te bepalen of ontsleuteling vereist is.
     */
    public boolean hasEncryptedBody(SOAPMessage message) {
        try {
            SOAPBody body = message.getSOAPBody();
            return body != null &&
                body.getElementsByTagNameNS(XML_ENC_NS, "EncryptedData").getLength() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    // ── ACK-detectie ──────────────────────────────────────────────────────────

    /**
     * Detecteert of een SOAP-bericht een ebMS2 {@code Acknowledgment} is.
     * Inkomende ACK's worden gebruikt om de status van uitgaande rm-berichten op DELIVERED te zetten.
     */
    public boolean isAcknowledgment(SOAPHeader soapHeader) {
        if (soapHeader == null) return false;
        return soapHeader.getElementsByTagNameNS(EBXML_MSG_NS, "Acknowledgment").getLength() > 0;
    }

    /**
     * Parseert het {@code RefToMessageId} uit een inkomend ACK-bericht.
     * Dit is het MessageId van het originele uitgaande bericht.
     */
    public String parseRefToMessageId(SOAPHeader soapHeader) {
        NodeList acks = soapHeader.getElementsByTagNameNS(EBXML_MSG_NS, "Acknowledgment");
        if (acks.getLength() == 0) return null;
        Element ack = (Element) acks.item(0);
        return getChildText(ack, "RefToMessageId");
    }

    // ── Uitgaand bericht opbouwen ─────────────────────────────────────────────

    /**
     * Construeert een SOAP 1.1 envelop vanuit een {@link EbxmlMessageHeader} voor uitgaande berichten.
     *
     * <p>Voegt de volledige ebXML MessageHeader toe inclusief optioneel {@code AckRequested}-element
     * (bij rm-profielen). Het bericht is daarna klaar voor signing/encryptie via de crypto-service.
     *
     * @param header ebXML MessageHeader DTO (van de backoffice)
     * @param requireAck of een Acknowledgment gevraagd moet worden (rm-profielen)
     * @return volledig gevuld {@link SOAPMessage}
     */
    public SOAPMessage buildOutboundSoap(EbxmlMessageHeader header, boolean requireAck) {
        return buildOutboundSoap(header, requireAck, List.of());
    }

    /**
     * Als {@link #buildOutboundSoap(EbxmlMessageHeader, boolean)}, met een {@code eb:Manifest} in de
     * SOAP Body die per bijlage een {@code cid:}-verwijzing bevat.
     */
    public SOAPMessage buildOutboundSoap(EbxmlMessageHeader header, boolean requireAck,
                                         List<String> attachmentContentIds) {
        try {
            MessageFactory mf = MessageFactory.newInstance();
            SOAPMessage msg   = mf.createMessage();
            SOAPEnvelope env  = msg.getSOAPPart().getEnvelope();
            SOAPHeader   sh   = msg.getSOAPHeader();

            // ── MessageHeader element ──────────────────────────────────────
            SOAPElement mh = sh.addChildElement("MessageHeader", "eb", EBXML_MSG_NS);
            mh.addAttribute(env.createName("mustUnderstand", "SOAP-ENV", SOAP_ENV_NS), "1");
            mh.addAttribute(env.createName("version", "eb", EBXML_MSG_NS), "2.0");

            // From
            SOAPElement from = mh.addChildElement("From", "eb", EBXML_MSG_NS);
            if (header.getFrom() != null) {
                for (PartyId pid : header.getFrom()) {
                    SOAPElement partyEl = from.addChildElement("PartyId", "eb", EBXML_MSG_NS);
                    if (pid.getType() != null && !pid.getType().isBlank()) {
                        partyEl.addAttribute(env.createName("type", "eb", EBXML_MSG_NS), pid.getType());
                    }
                    partyEl.addTextNode(pid.getValue());
                }
            }
            if (header.getFromRole() != null && !header.getFromRole().isBlank()) {
                addChild(from, "Role", EBXML_MSG_NS, header.getFromRole());
            }

            // To
            SOAPElement to = mh.addChildElement("To", "eb", EBXML_MSG_NS);
            if (header.getTo() != null) {
                for (PartyId pid : header.getTo()) {
                    SOAPElement partyEl = to.addChildElement("PartyId", "eb", EBXML_MSG_NS);
                    if (pid.getType() != null && !pid.getType().isBlank()) {
                        partyEl.addAttribute(env.createName("type", "eb", EBXML_MSG_NS), pid.getType());
                    }
                    partyEl.addTextNode(pid.getValue());
                }
            }
            if (header.getToRole() != null && !header.getToRole().isBlank()) {
                addChild(to, "Role", EBXML_MSG_NS, header.getToRole());
            }

            addChild(mh, "CPAId",          EBXML_MSG_NS, header.getCpaId());
            addChild(mh, "ConversationId", EBXML_MSG_NS, header.getConversationId());

            // Service
            SOAPElement svc = mh.addChildElement("Service", "eb", EBXML_MSG_NS);
            if (header.getService() != null) {
                if (header.getService().getType() != null) {
                    svc.addAttribute(
                        env.createName("type", "eb", EBXML_MSG_NS), header.getService().getType());
                }
                svc.addTextNode(header.getService().getValue());
            }

            addChild(mh, "Action", EBXML_MSG_NS, header.getAction());

            // MessageData (ebMS2 spec §3.1.6: <eb:MessageData>)
            // Sequence is XSD-conform: MessageId, Timestamp.
            SOAPElement mi = mh.addChildElement("MessageData", "eb", EBXML_MSG_NS);
            addChild(mi, "MessageId", EBXML_MSG_NS,
                header.getMessageInfo() != null && header.getMessageInfo().getMessageId() != null
                    ? header.getMessageInfo().getMessageId()
                    : UUID.randomUUID() + "@ebms-orchestrator");
            addChild(mi, "Timestamp", EBXML_MSG_NS, Instant.now().toString());

            // AckRequested (optioneel, rm-profielen)
            if (requireAck) {
                SOAPElement ackReq = sh.addChildElement("AckRequested", "eb", EBXML_MSG_NS);
                ackReq.addAttribute(env.createName("mustUnderstand", "SOAP-ENV", SOAP_ENV_NS), "1");
                ackReq.addAttribute(env.createName("signed", "eb", EBXML_MSG_NS), "false");
                ackReq.addAttribute(
                    env.createName("actor", "SOAP-ENV", SOAP_ENV_NS),
                    "urn:oasis:names:tc:ebxml-msg:actor:nextMSH");
            }

            if (attachmentContentIds != null && !attachmentContentIds.isEmpty()) {
                SOAPElement manifest = msg.getSOAPBody().addChildElement("Manifest", "eb", EBXML_MSG_NS);
                manifest.addAttribute(env.createName("version", "eb", EBXML_MSG_NS), "2.0");
                for (String contentId : attachmentContentIds) {
                    SOAPElement reference = manifest.addChildElement("Reference", "eb", EBXML_MSG_NS);
                    reference.addNamespaceDeclaration("xlink", XLINK_NS);
                    reference.addAttribute(env.createName("type", "xlink", XLINK_NS), "simple");
                    reference.addAttribute(env.createName("href", "xlink", XLINK_NS),
                        "cid:" + encodeContentId(contentId));
                }
            }

            msg.saveChanges();
            return msg;

        } catch (Exception e) {
            log.error("Fout bij opbouwen uitgaand SOAP-bericht", e);
            return createEmptyResponse();
        }
    }

    /**
     * Leest de {@code cid:}-verwijzingen uit {@code eb:Manifest} in de SOAP Body. Digikoppeling staat
     * alleen Content-ID-referenties toe (RFC 2392); externe verwijzingen worden geweigerd.
     *
     * @throws nl.logius.ebms.common.exception.EbmsException {@code MimeProblem} bij een niet-cid-verwijzing
     */
    public List<String> parseManifestContentIds(SOAPMessage message) {
        List<String> contentIds = new ArrayList<>();
        try {
            if (message == null || message.getSOAPBody() == null) {
                return contentIds;
            }
            NodeList references = message.getSOAPBody().getElementsByTagNameNS(EBXML_MSG_NS, "Reference");
            for (int i = 0; i < references.getLength(); i++) {
                Element reference = (Element) references.item(i);
                String href = reference.getAttributeNS(XLINK_NS, "href");
                if (href == null || !href.regionMatches(true, 0, "cid:", 0, 4)) {
                    throw new nl.logius.ebms.common.exception.EbmsException("MimeProblem",
                        "Manifest/Reference verwijst niet naar een cid: " + href);
                }
                contentIds.add(decodeContentId(href.substring(4)));
            }
        } catch (SOAPException e) {
            throw new nl.logius.ebms.common.exception.EbmsException("MimeProblem",
                "Manifest kon niet worden gelezen: " + e.getMessage());
        }
        return contentIds;
    }

    private static String encodeContentId(String contentId) {
        return java.net.URLEncoder.encode(contentId, java.nio.charset.StandardCharsets.UTF_8)
            .replace("+", "%20").replace("%40", "@");
    }

    private static String decodeContentId(String value) {
        return java.net.URLDecoder.decode(value.replace("+", "%2B"), java.nio.charset.StandardCharsets.UTF_8);
    }

    // ── Response factory-methoden ─────────────────────────────────────────

    /** Construeert een ebMS2-conforme SOAP ACK-response. */
    public SOAPMessage createAck(EbxmlMessageHeader originalHeader) {
        try {
            MessageFactory mf = MessageFactory.newInstance();
            SOAPMessage ack   = mf.createMessage();
            SOAPEnvelope env  = ack.getSOAPPart().getEnvelope();
            SOAPHeader   header = ack.getSOAPHeader();

            // Voeg MessageHeader toe voor de ACK
            SOAPElement msgHeader = header.addChildElement("MessageHeader", "eb", EBXML_MSG_NS);
            msgHeader.addAttribute(env.createName("mustUnderstand", "SOAP-ENV", SOAP_ENV_NS), "1");
            msgHeader.addAttribute(env.createName("version", "eb", EBXML_MSG_NS), "2.0");

            addParties(msgHeader, env, "From", originalHeader.getTo(), originalHeader.getToRole());
            addParties(msgHeader, env, "To", originalHeader.getFrom(), originalHeader.getFromRole());
            addChild(msgHeader, "CPAId", EBXML_MSG_NS, originalHeader.getCpaId());
            addChild(msgHeader, "ConversationId", EBXML_MSG_NS, originalHeader.getConversationId());

            // Service = urn:oasis:names:tc:ebxml-msg:service (system service)
            addChild(msgHeader, "Service", EBXML_MSG_NS, EBXML_PING_SERVICE);
            addChild(msgHeader, "Action",  EBXML_MSG_NS, "Acknowledgment");

            // MessageData (ebMS2 spec §3.1.6: <eb:MessageData>)
            // XSD-order: MessageId, Timestamp, RefToMessageId
            SOAPElement msgInfo = msgHeader.addChildElement("MessageData", "eb", EBXML_MSG_NS);
            addChild(msgInfo, "MessageId",      EBXML_MSG_NS,
                UUID.randomUUID() + "@ebms-orchestrator");
            addChild(msgInfo, "Timestamp",      EBXML_MSG_NS, Instant.now().toString());
            addChild(msgInfo, "RefToMessageId", EBXML_MSG_NS,
                originalHeader.getMessageInfo().getMessageId());

            // Acknowledgment element
            SOAPElement acknowledgment = header.addChildElement("Acknowledgment", "eb", EBXML_MSG_NS);
            acknowledgment.addAttribute(
                env.createName("mustUnderstand", "SOAP-ENV", SOAP_ENV_NS), "1");
            addChild(acknowledgment, "Timestamp",      EBXML_MSG_NS, Instant.now().toString());
            addChild(acknowledgment, "RefToMessageId", EBXML_MSG_NS,
                originalHeader.getMessageInfo().getMessageId());

            ack.saveChanges();
            return ack;

        } catch (SOAPException e) {
            log.error("Fout bij aanmaken ACK-response", e);
            return createEmptyResponse();
        }
    }

    private void addParties(SOAPElement parent, SOAPEnvelope env, String direction,
                            List<PartyId> parties, String role) throws SOAPException {
        SOAPElement directionElement = parent.addChildElement(direction, "eb", EBXML_MSG_NS);
        if (parties != null) {
            for (PartyId party : parties) {
                SOAPElement partyElement = directionElement.addChildElement("PartyId", "eb", EBXML_MSG_NS);
                if (party.getType() != null && !party.getType().isBlank()) {
                    partyElement.addAttribute(
                        env.createName("type", "eb", EBXML_MSG_NS), party.getType());
                }
                partyElement.addTextNode(party.getValue());
            }
        }
        if (role != null && !role.isBlank()) {
            addChild(directionElement, "Role", EBXML_MSG_NS, role);
        }
    }

    /** Construeert een lege SOAP-response (Best Effort – geen ACK vereist). */
    public SOAPMessage createEmptyResponse() {
        try {
            return MessageFactory.newInstance().createMessage();
        } catch (SOAPException e) {
            throw new RuntimeException("Kan lege SOAP-response niet aanmaken", e);
        }
    }

    /** Construeert een ebMS2 SOAP-faultbericht. */
    public SOAPMessage createErrorResponse(String errorCode, String errorDescription,
                                            String refToMessageId) {
        try {
            MessageFactory mf = MessageFactory.newInstance();
            SOAPMessage msg   = mf.createMessage();
            SOAPHeader  header = msg.getSOAPHeader();

            SOAPElement errorList = header.addChildElement("ErrorList", "eb", EBXML_MSG_NS);
            errorList.addAttribute(
                msg.getSOAPPart().getEnvelope().createName("mustUnderstand", "SOAP-ENV", SOAP_ENV_NS), "1");

            SOAPElement error = errorList.addChildElement("Error", "eb", EBXML_MSG_NS);
            error.addAttribute(
                msg.getSOAPPart().getEnvelope().createName("errorCode", "eb", EBXML_MSG_NS), errorCode);
            error.addAttribute(
                msg.getSOAPPart().getEnvelope().createName("severity", "eb", EBXML_MSG_NS), "Error");
            error.addAttribute(
                msg.getSOAPPart().getEnvelope().createName("codeContext", "eb", EBXML_MSG_NS),
                "urn:oasis:names:tc:ebxml-msg:service:errors");
            if (refToMessageId != null) {
                error.addAttribute(
                    msg.getSOAPPart().getEnvelope().createName("refToMessageInError", "eb", EBXML_MSG_NS),
                    refToMessageId);
            }
            SOAPElement desc = error.addChildElement("Description", "eb", EBXML_MSG_NS);
            desc.addTextNode(errorDescription);

            msg.saveChanges();
            return msg;

        } catch (SOAPException e) {
            log.error("Fout bij aanmaken ErrorList-response", e);
            return createEmptyResponse();
        }
    }

    /**
     * Detecteert een ebXML {@code eb:ErrorList} in het SOAP-antwoord van een partner
     * (ISO 15000-2 §4.1.6). Dit is de ebXML-equivalent van een SOAP {@code Fault}, maar zit in de
     * SOAP-header i.p.v. de body - {@code SOAPBody#hasFault()} alleen mist deze afwijzingen dus
     * volledig (zie {@link #createErrorResponse}, dat exact zo'n header-only respons opbouwt).
     *
     * @return foutdetail als er een ErrorList aanwezig is, anders {@code null}
     */
    public EbxmlError parseErrorList(SOAPMessage message) {
        try {
            SOAPHeader header = message.getSOAPHeader();
            if (header == null) return null;
            NodeList errorLists = header.getElementsByTagNameNS(EBXML_MSG_NS, "ErrorList");
            if (errorLists.getLength() == 0) return null;

            Element errorListEl = (Element) errorLists.item(0);
            NodeList errors = errorListEl.getElementsByTagNameNS(EBXML_MSG_NS, "Error");
            if (errors.getLength() == 0) {
                return new EbxmlError("EBXML_ERROR", "ErrorList zonder Error-detail ontvangen");
            }
            Element errorEl = (Element) errors.item(0);
            String errorCode = errorEl.getAttributeNS(EBXML_MSG_NS, "errorCode");
            String description = getChildText(errorEl, "Description");
            return new EbxmlError(
                errorCode != null && !errorCode.isBlank() ? errorCode : "EBXML_ERROR",
                description != null ? description : "Geen foutbeschrijving opgegeven");
        } catch (Exception e) {
            log.warn("Kon ErrorList niet parsen uit SOAP-antwoord: {}", e.getMessage());
            return null;
        }
    }

    /** Foutdetail uit een ebXML {@code eb:ErrorList}-respons van een partner. */
    public record EbxmlError(String errorCode, String description) {}

    /** Converteert een SOAP-bericht naar een XML-string (voor logging/opslag). */
    public String soapToString(SOAPMessage message) {
        try (java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream()) {
            message.writeTo(baos);
            return baos.toString(java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("Kan SOAP-bericht niet naar string serialiseren: {}", e.getMessage());
            return "<serialization-error/>";
        }
    }

    /** Parseert een SOAP XML-string terug naar een bericht, bijvoorbeeld na XML-DSig signing. */
    public SOAPMessage soapFromString(String xml) {
        try {
            return MessageFactory.newInstance().createMessage(
                new MimeHeaders(),
                new ByteArrayInputStream(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalArgumentException("Kan SOAP XML niet parsen", e);
        }
    }

    // ── Private helpers ───────────────────────────────────────────────────

    private List<PartyId> parsePartyIds(Element messageHeader, String parentElement) {
        List<PartyId> ids = new ArrayList<>();
        Element parent = getChild(messageHeader, parentElement);
        if (parent == null) return ids;
        NodeList partyIdNodes = parent.getElementsByTagNameNS(EBXML_MSG_NS, "PartyId");
        for (int i = 0; i < partyIdNodes.getLength(); i++) {
            Element el = (Element) partyIdNodes.item(i);
            ids.add(PartyId.builder()
                .value(el.getTextContent().trim())
                .type(el.getAttributeNS(EBXML_MSG_NS, "type"))
                .build());
        }
        return ids;
    }

    private ServiceType parseService(Element messageHeader) {
        Element el = getChild(messageHeader, "Service");
        if (el == null) return null;
        return ServiceType.builder()
            .value(el.getTextContent().trim())
            .type(el.getAttributeNS(EBXML_MSG_NS, "type"))
            .build();
    }

    private MessageInfo parseMessageInfo(Element messageHeader) {
        Element mi = getChild(messageHeader, "MessageData");
        if (mi == null) return null;
        String ts = getChildText(mi, "Timestamp");
        return MessageInfo.builder()
            .timestamp(ts != null ? Instant.parse(ts) : Instant.now())
            .messageId(getChildText(mi, "MessageId"))
            .refToMessageId(getChildText(mi, "RefToMessageId"))
            .build();
    }

    private AckRequested parseAckRequested(SOAPHeader soapHeader) {
        NodeList nl = soapHeader.getElementsByTagNameNS(EBXML_MSG_NS, "AckRequested");
        if (nl.getLength() == 0) return null;
        Element el = (Element) nl.item(0);
        return AckRequested.builder()
            .signed(Boolean.parseBoolean(el.getAttributeNS(EBXML_MSG_NS, "signed")))
            .actor(el.getAttribute("actor"))
            .mustUnderstand(true)
            .build();
    }

    private Element getChild(Element parent, String localName) {
        if (parent == null) return null;
        NodeList nl = parent.getElementsByTagNameNS(EBXML_MSG_NS, localName);
        return nl.getLength() > 0 ? (Element) nl.item(0) : null;
    }

    private String getChildText(Element parent, String localName) {
        Element child = getChild(parent, localName);
        return child != null ? child.getTextContent().trim() : null;
    }

    private void addChild(SOAPElement parent, String name, String ns, String text)
            throws SOAPException {
        SOAPElement el = parent.addChildElement(name, "eb", ns);
        if (text != null) el.addTextNode(text);
    }
}
