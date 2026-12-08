package nl.logius.ebms.crypto.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import nl.logius.ebms.common.exception.XmlSecurityException;
import nl.logius.ebms.crypto.dto.AttachmentDigest;
import nl.logius.ebms.crypto.entity.CryptoAuditLogEntity;
import nl.logius.ebms.crypto.repository.CryptoAuditLogRepository;
import org.apache.xml.security.Init;
import org.apache.xml.security.c14n.Canonicalizer;
import org.apache.xml.security.algorithms.SignatureAlgorithm;
import org.apache.xml.security.signature.SignedInfo;
import org.apache.xml.security.signature.XMLSignature;
import org.apache.xml.security.transforms.Transforms;
import org.apache.xml.security.utils.Constants;
import org.springframework.stereotype.Service;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.List;

/**
 * XML-DSig ondertekening en verificatie conform:
 * <ul>
 *   <li>W3C XML Signature Syntax and Processing (XML-DSig)</li>
 *   <li>Digikoppeling Beveiligingsstandaarden – Certificaat- en Sleutelbeheer</li>
 * </ul>
 *
 * <p>Ondersteunde algoritmen:
 * <ul>
 *   <li>RSA-SHA256 ({@code http://www.w3.org/2001/04/xmldsig-more#rsa-sha256})</li>
 *   <li>ECDSA-SHA256 ({@code http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha256})</li>
 * </ul>
 *
 * <p>Canonicalisatie: Exclusive C14N zonder comments
 * ({@code http://www.w3.org/2001/10/xml-exc-c14n#})
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class XmlSigningService {

    private static final String DIGEST_SHA256 = "http://www.w3.org/2001/04/xmlenc#sha256";

    private final KeyStoreService         keyStoreService;
    private final CryptoAuditLogRepository auditLogRepository;

    static {
        // Initialiseer Apache Santuario (eenmalig via static block)
        Init.init();
    }

    // ── Ondertekening ─────────────────────────────────────────────────────

    /**
     * Ondertekent het XML-document met de private sleutel van de gegeven alias.
     * Produceert een enveloped XML-DSig handtekening.
     *
     * @param xmlContent het te ondertekenen XML-document (UTF-8 string)
     * @param keyAlias   alias in de KeyStore
     * @param messageId  bericht-ID voor audit (mag null zijn)
     * @return het ondertekende XML-document als UTF-8 string
     * @throws XmlSecurityException bij een ondertekeningsfout
     */
    public String sign(String xmlContent, String keyAlias, String messageId) {
        return sign(xmlContent, keyAlias, messageId, null, null);
        }

    public String sign(String xmlContent, String keyAlias, String messageId,
            String requestedHashFunction, String requestedSignatureAlgorithm) {
        return sign(xmlContent, keyAlias, messageId, requestedHashFunction, requestedSignatureAlgorithm, null);
    }

    /**
     * Zoals {@link #sign(String, String, String, String, String)}, met extra {@code cid:}-references voor
     * bijlagen. De digests zijn vooraf door de aanroeper berekend; de bytes zelf zijn hier niet nodig.
     */
    public String sign(String xmlContent, String keyAlias, String messageId,
            String requestedHashFunction, String requestedSignatureAlgorithm,
            List<AttachmentDigest> attachmentDigests) {
        long startMs = System.currentTimeMillis();
        try {
            Document doc = parseXml(xmlContent);

            // ── SOAP-aware handtekening-parent bepalen ─────────────────────
            // Enveloped signature ONDER het root-element (soapenv:Envelope) is een
            // schema-violation (Envelope mag alleen Header + Body als children hebben),
            // waardoor SAAJ/CXF de handtekening bij ontvangst stilletjes verwerpt.
            // Zoek daarom eerst de SOAP Header en gebruik die als parent; val terug op
            // het root-element voor niet-SOAP XML.
            Node signatureParent = doc.getDocumentElement(); // Default fallback naar root

            NodeList headers = doc.getElementsByTagNameNS(
                "http://schemas.xmlsoap.org/soap/envelope/", "Header");
            if (headers.getLength() == 0) {
                headers = doc.getElementsByTagNameNS(
                    "http://www.w3.org/2003/05/soap-envelope", "Header");
            }
            if (headers.getLength() == 0) {
                headers = doc.getElementsByTagName("soapenv:Header");
            }
            if (headers.getLength() == 0) {
                headers = doc.getElementsByTagName("SOAP-ENV:Header");
            }

            if (headers.getLength() > 0) {
                signatureParent = headers.item(0);
                log.debug("[XML-SIGN] SOAP Header gevonden - handtekening wordt toegevoegd aan de SOAP Header");
            }

            PrivateKey     privateKey = keyStoreService.getPrivateKey(keyAlias);
            X509Certificate cert      = keyStoreService.getCertificate(keyAlias);

            // Bepaal algoritme op basis van sleuteltype
            String sigAlgo = normalizeSignatureAlgorithm(
                requestedSignatureAlgorithm != null && !requestedSignatureAlgorithm.isBlank()
                    ? requestedSignatureAlgorithm : determineSignatureAlgorithm(cert));
            String digestAlgo = normalizeDigestAlgorithm(
                requestedHashFunction != null && !requestedHashFunction.isBlank()
                    ? requestedHashFunction : "http://www.w3.org/2001/04/xmlenc#sha256");
            validateAlgorithms(cert, sigAlgo, digestAlgo);
            warnLegacyAlgorithm(messageId, sigAlgo, digestAlgo);

            // Maak XMLSignature aan (enveloped) en voeg toe aan de bepaalde parent
            XMLSignature signature = new XMLSignature(doc, "", sigAlgo);
            signatureParent.appendChild(signature.getElement());

            // Voeg transforms toe: enveloped signature + exclusive C14N
            Transforms transforms = new Transforms(doc);
            transforms.addTransform(Transforms.TRANSFORM_ENVELOPED_SIGNATURE);
            transforms.addTransform(Canonicalizer.ALGO_ID_C14N_EXCL_OMIT_COMMENTS);

            // Onderteken het root-element (lege URI = geheel document)
            // SHA-256 digest URI: stabiele W3C-constante (vervangt Constants.ALGO_ID_DIGEST_SHA256
            // dat vervallen is in Santuario 3.0.6)
            signature.addDocument("", transforms, digestAlgo);

            boolean withAttachments = attachmentDigests != null && !attachmentDigests.isEmpty();
            if (withAttachments) {
                if (!DIGEST_SHA256.equals(digestAlgo)) {
                    throw new XmlSecurityException(
                        "Bijlagen kunnen alleen met SHA-256 als digest-algoritme worden ondertekend");
                }
                for (AttachmentDigest attachment : attachmentDigests) {
                    // Zonder transforms: de digest gaat over de ruwe bytes van het MIME-deel
                    signature.addDocument("cid:" + attachment.getContentId(), null, digestAlgo);
                }
            }

            // Voeg KeyInfo toe (certificaat voor verificatie)
            signature.addKeyInfo(cert);
            signature.addKeyInfo(cert.getPublicKey());

            // Onderteken
            if (withAttachments) {
                signWithPresetDigests(signature, privateKey, attachmentDigests);
            } else {
                signature.sign(privateKey);
            }

            String signedXml = serializeDocument(doc);
            persistAudit("XML_SIGN", keyAlias, messageId, "SUCCESS", null, null,
                (int)(System.currentTimeMillis() - startMs));
            log.info("[XML-SIGN] Ondertekend: keyAlias={} messageId={} signatureAlgorithm={} digestAlgorithm={}",
                keyAlias, messageId, sigAlgo, digestAlgo);
            return signedXml;

        } catch (XmlSecurityException e) {
            persistAudit("XML_SIGN", keyAlias, messageId, "FAILURE",
                "SecurityFailure", e.getMessage(),
                (int)(System.currentTimeMillis() - startMs));
            throw e;
        } catch (Exception e) {
            persistAudit("XML_SIGN", keyAlias, messageId, "FAILURE",
                "SecurityFailure", e.getMessage(),
                (int)(System.currentTimeMillis() - startMs));
            throw new XmlSecurityException("XML-ondertekening mislukt: " + e.getMessage(), e);
        }
    }

    /**
     * Ondertekent zoals {@link XMLSignature#sign}, maar neemt de digests van de {@code cid:}-references
     * over van de aanroeper in plaats van de bijlage-bytes te dereferencen. Reference 0 (de envelop)
     * wordt gewoon berekend.
     */
    private void signWithPresetDigests(XMLSignature signature, PrivateKey privateKey,
                                       List<AttachmentDigest> attachmentDigests) throws Exception {
        SignedInfo signedInfo = signature.getSignedInfo();
        signedInfo.item(0).generateDigestValue();
        for (int i = 0; i < attachmentDigests.size(); i++) {
            Element reference = signedInfo.item(i + 1).getElement();
            Node digestValue = reference.getElementsByTagNameNS(Constants.SignatureSpecNS, "DigestValue").item(0);
            digestValue.setTextContent(attachmentDigests.get(i).getDigestValue());
        }

        ByteArrayOutputStream canonicalSignedInfo = new ByteArrayOutputStream();
        signedInfo.signInOctetStream(canonicalSignedInfo);
        SignatureAlgorithm algorithm = signedInfo.getSignatureAlgorithm();
        algorithm.initSign(privateKey);
        algorithm.update(canonicalSignedInfo.toByteArray());
        byte[] value = algorithm.sign();
        signature.getElement().getElementsByTagNameNS(Constants.SignatureSpecNS, "SignatureValue").item(0)
            .setTextContent(Base64.getEncoder().encodeToString(value));
    }

    // ── Verificatie ───────────────────────────────────────────────────────

    /**
     * Verifieert de XML-DSig handtekening in het ondertekende XML-document.
     *
     * @param signedXml het ondertekende XML-document (UTF-8 string)
     * @param messageId bericht-ID voor audit (mag null zijn)
     * @return true als de handtekening geldig is
     * @throws XmlSecurityException bij een verwerkingsfout
     */
    public boolean verify(String signedXml, String messageId) {
        return verify(signedXml, messageId, null);
    }

    /** Verifieert met het expliciet door CPA geleverde partnercertificaat wanneer aanwezig. */
    public boolean verify(String signedXml, String messageId, String certificatePem) {
        long startMs = System.currentTimeMillis();
        try {
            Document doc = parseXml(signedXml);

            // Zoek het Signature-element
            NodeList signatures = doc.getElementsByTagNameNS(Constants.SignatureSpecNS, "Signature");
            if (signatures.getLength() == 0) {
                log.warn("[XML-VERIFY] Geen Signature-element gevonden, messageId={}", messageId);
                return false;
            }

            Element signatureElement = (Element) signatures.item(0);
            XMLSignature signature   = new XMLSignature(signatureElement, "");

            if (certificatePem == null || certificatePem.isBlank()) {
                throw new XmlSecurityException(
                    "Signature verification failed: trusted CPA signing certificate is required");
            }
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            X509Certificate cert = (X509Certificate) factory.generateCertificate(
                new ByteArrayInputStream(certificatePem.getBytes(StandardCharsets.UTF_8)));
            cert.checkValidity();
            boolean valid = signature.checkSignatureValue(cert);
            log.debug("[XML-VERIFY] CPA-certificaat: subject={}", cert.getSubjectX500Principal());

            String result = valid ? "SUCCESS" : "FAILURE";
            persistAudit("XML_VERIFY", null, messageId, result,
                valid ? null : "SignatureInvalid",
                valid ? null : "Handtekening kon niet worden geverifieerd",
                (int)(System.currentTimeMillis() - startMs));
            log.info("[XML-VERIFY] messageId={} valid={}", messageId, valid);
            return valid;

        } catch (Exception e) {
            persistAudit("XML_VERIFY", null, messageId, "FAILURE",
                "SecurityFailure", e.getMessage(),
                (int)(System.currentTimeMillis() - startMs));
            throw new XmlSecurityException("XML-verificatie mislukt: " + e.getMessage(), e);
        }
    }

    // ── C14N canonicalisatie ──────────────────────────────────────────────

    /**
     * Voert Exclusive XML Canonicalization (C14N) uit op het gegeven XML-document.
     * Vereist voor reproduceerbare handtekeningen over netwerkgrenzen.
     *
     * @param xmlContent het XML-document
     * @return gecanonicaliseerde XML als UTF-8 byte-array
     */
    public byte[] canonicalize(String xmlContent) {
        try {
            Document doc = parseXml(xmlContent);
            Canonicalizer c14n = Canonicalizer.getInstance(
                Canonicalizer.ALGO_ID_C14N_EXCL_OMIT_COMMENTS);
            // Santuario 3.0.6: canonicalizeSubtree vereist nu een OutputStream-parameter
            // (de variant die byte[] retourneert is vervallen)
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            c14n.canonicalizeSubtree(doc.getDocumentElement(), baos);
            return baos.toByteArray();
        } catch (Exception e) {
            throw new XmlSecurityException("C14N-canonicalisatie mislukt: " + e.getMessage(), e);
        }
    }

    // ── Private helpers ───────────────────────────────────────────────────

    private Document parseXml(String xmlContent) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); // XXE-preventie
        DocumentBuilder db = dbf.newDocumentBuilder();
        return db.parse(new ByteArrayInputStream(xmlContent.getBytes(StandardCharsets.UTF_8)));
    }

    private String serializeDocument(Document doc) throws Exception {
        TransformerFactory tf = TransformerFactory.newInstance();
        Transformer transformer = tf.newTransformer();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        transformer.transform(new DOMSource(doc), new StreamResult(baos));
        return baos.toString(StandardCharsets.UTF_8);
    }

    private String determineSignatureAlgorithm(X509Certificate cert) {
        String algorithm = cert.getPublicKey().getAlgorithm();
        return switch (algorithm) {
            case "EC"  -> XMLSignature.ALGO_ID_SIGNATURE_ECDSA_SHA256;
            default    -> XMLSignature.ALGO_ID_SIGNATURE_RSA_SHA256;
        };
    }

    private String normalizeDigestAlgorithm(String hashFunction) {
        if (hashFunction == null || hashFunction.isBlank()) {
            return "http://www.w3.org/2001/04/xmlenc#sha256";
        }
        String normalized = hashFunction.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case "sha1", "sha-1", "http://www.w3.org/2000/09/xmldsig#sha1" ->
                "http://www.w3.org/2000/09/xmldsig#sha1";
            case "sha256", "sha-256", "http://www.w3.org/2001/04/xmlenc#sha256",
                 "http://www.w3.org/2001/04/xmldsig-more#sha256" ->
                "http://www.w3.org/2001/04/xmlenc#sha256";
            default -> hashFunction.trim();
        };
    }

    private String normalizeSignatureAlgorithm(String signatureAlgorithm) {
        if (signatureAlgorithm == null || signatureAlgorithm.isBlank()) {
            return signatureAlgorithm;
        }
        String normalized = signatureAlgorithm.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (normalized) {
            case "rsa-sha1", "rsa_sha1", "http://www.w3.org/2000/09/xmldsig#rsa-sha1" ->
                "http://www.w3.org/2000/09/xmldsig#rsa-sha1";
            case "rsa-sha256", "rsa_sha256", "http://www.w3.org/2001/04/xmldsig-more#rsa-sha256" ->
                "http://www.w3.org/2001/04/xmldsig-more#rsa-sha256";
            case "ecdsa-sha256", "ecdsa_sha256", "http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha256" ->
                "http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha256";
            default -> signatureAlgorithm.trim();
        };
    }

    private void validateAlgorithms(X509Certificate cert, String signatureAlgorithm,
            String hashFunction) {
        boolean rsa = "http://www.w3.org/2000/09/xmldsig#rsa-sha1".equals(signatureAlgorithm)
            || "http://www.w3.org/2001/04/xmldsig-more#rsa-sha256".equals(signatureAlgorithm);
        boolean ec = "http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha256".equals(signatureAlgorithm);
        boolean digest = "http://www.w3.org/2000/09/xmldsig#sha1".equals(hashFunction)
            || "http://www.w3.org/2001/04/xmlenc#sha256".equals(hashFunction);
        if (!digest || (!rsa && !ec)) {
            throw new XmlSecurityException("Unsupported CPA signature or hash algorithm");
        }
        String keyType = cert.getPublicKey().getAlgorithm();
        if ((rsa && !"RSA".equalsIgnoreCase(keyType)) || (ec && !"EC".equalsIgnoreCase(keyType))) {
            throw new XmlSecurityException("CPA signature algorithm does not match signing key type");
        }
    }

    private void warnLegacyAlgorithm(String messageId, String signatureAlgorithm, String hashFunction) {
        if (signatureAlgorithm.contains("sha1") || hashFunction.endsWith("#sha1")) {
            log.warn("[CRYPTO] Legacy SHA-1 algorithm detected: messageId={} signatureAlgorithm={} hashFunction={}",
                messageId, signatureAlgorithm, hashFunction);
        }
    }

    private void persistAudit(String operation, String keyAlias, String messageId,
                                String result, String errorCode, String errorDetail,
                                int durationMs) {
        try {
            auditLogRepository.save(CryptoAuditLogEntity.builder()
                .operation(operation)
                .keyAlias(keyAlias)
                .messageId(messageId)
                .result(result)
                .errorCode(errorCode)
                .errorDetail(errorDetail)
                .durationMs(durationMs)
                .build());
        } catch (Exception e) {
            log.warn("Auditlog kon niet worden opgeslagen: {}", e.getMessage());
        }
    }
}
