package nl.logius.ebms.orchestrator.payload;

import java.io.InputStream;

/** Geopende payload: de te lezen stream en de bijbehorende grootte in bytes. */
public record PayloadContent(InputStream stream, long size) {
}
