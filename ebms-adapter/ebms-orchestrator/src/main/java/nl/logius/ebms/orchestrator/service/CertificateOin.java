package nl.logius.ebms.orchestrator.service;

import lombok.extern.slf4j.Slf4j;

import javax.naming.ldap.LdapName;
import javax.naming.ldap.Rdn;
import javax.security.auth.x500.X500Principal;
import java.security.cert.X509Certificate;

/** Leest het OIN uit het subject van een certificaat (PKIoverheid: attribuut {@code serialNumber}). */
@Slf4j
public final class CertificateOin {

    private static final String SERIAL_NUMBER_OID = "2.5.4.5";

    private CertificateOin() {
    }

    /** @return de waarde van subject-{@code serialNumber}, of {@code null} als die ontbreekt of niet te parsen is */
    public static String fromSubject(X509Certificate cert) {
        try {
            LdapName name = new LdapName(cert.getSubjectX500Principal().getName(X500Principal.RFC1779));
            for (Rdn rdn : name.getRdns()) {
                String type = rdn.getType();
                if ("SERIALNUMBER".equalsIgnoreCase(type) || type.endsWith(SERIAL_NUMBER_OID)) {
                    return String.valueOf(rdn.getValue());
                }
            }
        } catch (Exception e) {
            log.debug("Subject van certificaat niet te parsen: {}", e.getMessage());
        }
        return null;
    }
}
