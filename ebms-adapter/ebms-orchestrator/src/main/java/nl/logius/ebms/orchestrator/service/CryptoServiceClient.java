package nl.logius.ebms.orchestrator.service;

import lombok.extern.slf4j.Slf4j;
import nl.logius.ebms.common.exception.EbmsException;
import nl.logius.ebms.common.exception.XmlSecurityException;
import nl.logius.ebms.common.model.cpa.PartnerCertificateDto;
import nl.logius.ebms.common.model.crypto.DecryptResponse;
import nl.logius.ebms.common.model.crypto.EncryptResponse;
import nl.logius.ebms.common.model.crypto.SignResponse;
import nl.logius.ebms.common.model.crypto.VerifyResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.List;

/**
 * Zero-Trust facade naar de afgeschermde {@code crypto-service} (:8082).
 *
 * <p>Strict Privileged Separation (BIO / Logius): de orchestrator heeft
 * <strong>nooit</strong> directe toegang tot keystores of private keys.
 * Alle cryptografische bewerkingen verlopen uitsluitend via dit doorgeefluik.
 *
 * <p>HTTP 4xx / 5xx responses van de crypto-service worden vertaald naar
 * {@link XmlSecurityException}, zodat het type fout uniform afgehandeld wordt.
 */
@Service
@Slf4j
public class CryptoServiceClient {

    private final RestClient cryptoRestClient;

    public CryptoServiceClient(@Qualifier("cryptoRestClient") RestClient cryptoRestClient) {
        this.cryptoRestClient = cryptoRestClient;
    }

    // ── XML-DSig ─────────────────────────────────────────────────────────────

    /**
     * Ondertekent een XML-document met de private key van het opgegeven alias
     * (RSA-SHA256 of ECDSA-SHA256, conform Digikoppeling PKIoverheid-vereisten).
     *
     * @param xmlContent  het te ondertekenen XML-document (UTF-8)
     * @param keyAlias    alias van de signing-key in de keystore van de crypto-service
     * @param messageId   ebXML MessageId (gebruikt voor audit-logging)
     * @return ondertekend XML-document als string
     * @throws XmlSecurityException bij fout in de crypto-service
     */
    public String sign(String xmlContent, String keyAlias, String messageId) {
        return sign(xmlContent, keyAlias, messageId, null, null);
    }

    public String sign(String xmlContent, String keyAlias, String messageId,
            String hashFunction, String signatureAlgorithm) {
        return sign(xmlContent, keyAlias, messageId, hashFunction, signatureAlgorithm, Map.of());
    }

    /**
     * Zoals hierboven, maar dekt ook bijlagen in dezelfde handtekening. De crypto-service krijgt alleen de
     * digest (base64 SHA-256) per Content-ID, nooit de bytes.
     *
     * @param attachmentDigests Content-ID (zonder {@code <>}) naar base64-digest, in verzendvolgorde
     */
    public String sign(String xmlContent, String keyAlias, String messageId,
            String hashFunction, String signatureAlgorithm, Map<String, String> attachmentDigests) {
        log.debug("[CRYPTO] Ondertekenen: messageId={} keyAlias={}", messageId, keyAlias);
        try {
            Map<String, Object> request = new java.util.HashMap<>();
            request.put("xmlContent", xmlContent);
            request.put("keyAlias", keyAlias);
            request.put("messageId", messageId);
            if (hashFunction != null && !hashFunction.isBlank()) {
                request.put("hashFunction", hashFunction);
            }
            if (signatureAlgorithm != null && !signatureAlgorithm.isBlank()) {
                request.put("signatureAlgorithm", signatureAlgorithm);
            }
            if (attachmentDigests != null && !attachmentDigests.isEmpty()) {
                request.put("attachmentDigests", attachmentDigests.entrySet().stream()
                    .map(e -> Map.of("contentId", e.getKey(), "digestValue", e.getValue()))
                    .toList());
            }
            ResponseEntity<SignResponse> response = cryptoRestClient.post()
                .uri("/api/crypto/sign")
                .body(request)
                .retrieve()
                .toEntity(SignResponse.class);

            if (response.getBody() == null || response.getBody().getSignedXml() == null) {
                throw new XmlSecurityException("Lege signing-respons ontvangen van crypto-service");
            }
            log.debug("[CRYPTO] Ondertekening geslaagd: messageId={}", messageId);
            return response.getBody().getSignedXml();

        } catch (HttpStatusCodeException e) {
            log.error("[CRYPTO] Signing mislukt: messageId={} status={}", messageId, e.getStatusCode());
            throw mapCryptoHttpFailure("XML-DSig signing", e);
        } catch (XmlSecurityException e) {
            throw e;
        } catch (RestClientException e) {
            log.error("[CRYPTO] Signing onbereikbaar: messageId={}", messageId, e);
            throw temporaryCryptoFailure(e);
        } catch (Exception e) {
            log.error("[CRYPTO] Onverwachte signing-fout: messageId={}", messageId, e);
            throw new XmlSecurityException("XML-DSig signing mislukt");
        }
    }

    /**
     * Verifieert de XML-DSig handtekening van een inkomend bericht.
     *
     * @param signedXml het ondertekend XML-document
     * @param messageId ebXML MessageId
     * @return {@code true} als de handtekening geldig is
     * @throws XmlSecurityException bij een ongeldige handtekening of servicefout
     */
    public boolean verify(String signedXml, String messageId) {
        return verify(signedXml, messageId, null);
    }

    public boolean verify(String signedXml, String messageId, String certificatePem) {
        log.debug("[CRYPTO] Verificatie: messageId={}", messageId);
        try {
            Map<String, String> request = new java.util.HashMap<>();
            request.put("signedXml", signedXml);
            request.put("messageId", messageId);
            if (certificatePem != null && !certificatePem.isBlank()) {
                request.put("certificatePem", certificatePem);
            }
            ResponseEntity<VerifyResponse> response = cryptoRestClient.post()
                .uri("/api/crypto/verify")
                .body(request)
                .retrieve()
                .toEntity(VerifyResponse.class);

            if (response.getBody() == null) {
                throw new XmlSecurityException("Lege verify-respons ontvangen van crypto-service");
            }
            boolean valid = Boolean.TRUE.equals(response.getBody().isValid());
            log.debug("[CRYPTO] Verificatie resultaat: messageId={} valid={}", messageId, valid);

            if (!valid) {
                throw new XmlSecurityException(
                    "XML-DSig handtekening ongeldig voor messageId=" + messageId);
            }
            return true;

        } catch (HttpStatusCodeException e) {
            log.error("[CRYPTO] Verificatie mislukt: messageId={} status={}", messageId, e.getStatusCode());
            throw mapCryptoHttpFailure("XML-DSig verificatie", e);
        } catch (XmlSecurityException e) {
            throw e;
        } catch (RestClientException e) {
            log.error("[CRYPTO] Verificatie onbereikbaar: messageId={}", messageId, e);
            throw temporaryCryptoFailure(e);
        } catch (Exception e) {
            log.error("[CRYPTO] Onverwachte verificatiefout: messageId={}", messageId, e);
            throw new XmlSecurityException("XML-DSig verificatie mislukt");
        }
    }

    /**
     * Verifieert tegen alle geldige signingcertificaten uit de CPA, zodat een
     * gecontroleerde certificaatrotatie geen berichten onderbreekt.
     */
    public boolean verifyAgainstCertificates(String signedXml, String messageId,
            List<PartnerCertificateDto> certificates) {
        if (certificates == null || certificates.isEmpty()) {
            throw new XmlSecurityException(
                "Signature verification failed: no CPA registered signing certificate for sender");
        }

        XmlSecurityException lastFailure = null;
        for (PartnerCertificateDto certificate : certificates) {
            if (certificate == null || certificate.getCertificatePem() == null
                    || certificate.getCertificatePem().isBlank()) {
                continue;
            }
            try {
                return verify(signedXml, messageId, certificate.getCertificatePem());
            } catch (XmlSecurityException e) {
                lastFailure = e;
            }
        }

        throw new XmlSecurityException(
            "Signature verification failed: certificate does not match CPA registered signing certificates for sender",
            lastFailure);
    }

    // ── XML-Enc ───────────────────────────────────────────────────────────────

    /**
     * Versleutelt een XML-document met AES-256-GCM (sessiesleutel ingepakt via RSA-OAEP).
     *
     * @param xmlContent     het te versleutelen XML-document
     * @param recipientAlias alias van het ontvangerscertificaat in de keystore
     * @param messageId      ebXML MessageId
     * @return versleuteld XML-document als string
     * @throws XmlSecurityException bij fout in de crypto-service
     */
    public String encrypt(String xmlContent, String recipientAlias, String messageId) {
        log.debug("[CRYPTO] Versleutelen: messageId={} recipientAlias={}", messageId, recipientAlias);
        try {
            ResponseEntity<EncryptResponse> response = cryptoRestClient.post()
                .uri("/api/crypto/encrypt")
                .body(Map.of(
                    "xmlContent",       xmlContent,
                    "recipientKeyAlias", recipientAlias,
                    "messageId",        messageId))
                .retrieve()
                .toEntity(EncryptResponse.class);

            if (response.getBody() == null || response.getBody().getEncryptedXml() == null) {
                throw new XmlSecurityException("Lege encrypt-respons ontvangen van crypto-service");
            }
            log.debug("[CRYPTO] Versleuteling geslaagd: messageId={}", messageId);
            return response.getBody().getEncryptedXml();

        } catch (HttpStatusCodeException e) {
            log.error("[CRYPTO] Versleuteling mislukt: messageId={} status={}", messageId, e.getStatusCode());
            throw mapCryptoHttpFailure("XML-Enc versleuteling", e);
        } catch (XmlSecurityException e) {
            throw e;
        } catch (RestClientException e) {
            log.error("[CRYPTO] Versleuteling onbereikbaar: messageId={}", messageId, e);
            throw temporaryCryptoFailure(e);
        } catch (Exception e) {
            log.error("[CRYPTO] Onverwachte versleutelingsfout: messageId={}", messageId, e);
            throw new XmlSecurityException("XML-Enc versleuteling mislukt");
        }
    }

    /**
     * Ontsleutelt een XML-Enc bericht met de private key van het opgegeven alias.
     *
     * @param encryptedXml het versleuteld XML-document
     * @param keyAlias     alias van de decryptie-key in de keystore
     * @param messageId    ebXML MessageId
     * @return ontsleuteld XML-document als string
     * @throws XmlSecurityException bij fout in de crypto-service
     */
    public String decrypt(String encryptedXml, String keyAlias, String messageId) {
        log.debug("[CRYPTO] Ontsleutelen: messageId={} keyAlias={}", messageId, keyAlias);
        try {
            ResponseEntity<DecryptResponse> response = cryptoRestClient.post()
                .uri("/api/crypto/decrypt")
                .body(Map.of(
                    "encryptedXml", encryptedXml,
                    "keyAlias",     keyAlias,
                    "messageId",    messageId))
                .retrieve()
                .toEntity(DecryptResponse.class);

            if (response.getBody() == null || response.getBody().getDecryptedXml() == null) {
                throw new XmlSecurityException("Lege decrypt-respons ontvangen van crypto-service");
            }
            log.debug("[CRYPTO] Ontsleuteling geslaagd: messageId={}", messageId);
            return response.getBody().getDecryptedXml();

        } catch (HttpStatusCodeException e) {
            log.error("[CRYPTO] Ontsleuteling mislukt: messageId={} status={}", messageId, e.getStatusCode());
            throw mapCryptoHttpFailure("XML-Enc ontsleuteling", e);
        } catch (XmlSecurityException e) {
            throw e;
        } catch (RestClientException e) {
            log.error("[CRYPTO] Ontsleuteling onbereikbaar: messageId={}", messageId, e);
            throw temporaryCryptoFailure(e);
        } catch (Exception e) {
            log.error("[CRYPTO] Onverwachte ontsleutelingsfout: messageId={}", messageId, e);
            throw new XmlSecurityException("XML-Enc ontsleuteling mislukt");
        }
    }

    private RuntimeException mapCryptoHttpFailure(String operation, HttpStatusCodeException failure) {
        HttpStatusCode status = failure.getStatusCode();
        int code = status.value();
        if (status.is5xxServerError() || code == 401 || code == 403 || code == 408 || code == 429) {
            return new EbmsException("TEMPORARY_FAILURE",
                "Crypto-service tijdelijk niet beschikbaar", failure);
        }
        return new XmlSecurityException(operation + " geweigerd door crypto-service");
    }

    private EbmsException temporaryCryptoFailure(Exception cause) {
        return new EbmsException("TEMPORARY_FAILURE",
            "Crypto-service tijdelijk niet beschikbaar", cause);
    }
}
