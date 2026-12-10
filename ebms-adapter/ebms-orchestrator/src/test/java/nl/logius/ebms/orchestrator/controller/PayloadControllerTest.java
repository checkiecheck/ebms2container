package nl.logius.ebms.orchestrator.controller;

import nl.logius.ebms.orchestrator.payload.FileSystemPayloadStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PayloadControllerTest {

    @TempDir
    Path root;

    private MockMvc mvc(long maxBytes) {
        return MockMvcBuilders.standaloneSetup(
            new PayloadController(new FileSystemPayloadStore(root.toString(), maxBytes))).build();
    }

    @Test
    void upload_storesBinaryBodyAndReturnsAttachmentFields() throws Exception {
        byte[] body = {0, 1, (byte) 0xFF, 'a'};

        mvc(1024).perform(post("/api/payloads").contentType("application/pdf").content(body))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.ref").value(org.hamcrest.Matchers.startsWith("upload/")))
            .andExpect(jsonPath("$.contentType").value("application/pdf"))
            .andExpect(jsonPath("$.size").value(4))
            .andExpect(jsonPath("$.sha256").value(org.hamcrest.Matchers.hasLength(64)));

        assertThat(root.resolve("upload")).isDirectory();

        mvc(1024).perform(post("/api/payloads").header("X-Filename", "../map/18014093.xbrl").content(body))
            .andExpect(jsonPath("$.fileName").value("18014093.xbrl"));
        mvc(1024).perform(post("/api/payloads").content(body)).andExpect(jsonPath("$.fileName").doesNotExist());
    }

    @Test
    void download_streamsStoredBytesAndRejectsUnknownOrEscapingRefs() throws Exception {
        byte[] body = {0, 1, (byte) 0xFF, 'a'};
        String ref = com.fasterxml.jackson.databind.json.JsonMapper.builder().build().readTree(
            mvc(1024).perform(post("/api/payloads").content(body)).andReturn().getResponse().getContentAsString())
            .get("ref").asText();

        byte[] downloaded = mvc(1024).perform(get("/api/payloads").param("ref", ref))
            .andExpect(status().isOk())
            .andExpect(header().longValue("Content-Length", 4))
            .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
            .andReturn().getResponse().getContentAsByteArray();
        assertThat(downloaded).isEqualTo(body);

        mvc(1024).perform(get("/api/payloads").param("ref", "upload/bestaat-niet")).andExpect(status().isNotFound());
        mvc(1024).perform(get("/api/payloads").param("ref", "../etc/passwd")).andExpect(status().isNotFound());
    }

    @Test
    void upload_defaultsContentTypeAndRejectsEmptyAndOversizedBodies() throws Exception {
        mvc(1024).perform(post("/api/payloads").content(new byte[] {1}))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.contentType").value(MediaType.APPLICATION_OCTET_STREAM_VALUE));

        mvc(1024).perform(post("/api/payloads").content(new byte[0])).andExpect(status().isBadRequest());
        mvc(4).perform(post("/api/payloads").content(new byte[10])).andExpect(status().isPayloadTooLarge());
    }
}
