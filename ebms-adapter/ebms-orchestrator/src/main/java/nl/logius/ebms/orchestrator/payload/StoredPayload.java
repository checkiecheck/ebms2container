package nl.logius.ebms.orchestrator.payload;

/**
 * Resultaat van het wegschrijven van een payload: de verwijzing plus de tijdens het schrijven
 * vastgestelde grootte (bytes) en SHA-256 (hex).
 */
public record StoredPayload(String ref, long size, String sha256) {
}
