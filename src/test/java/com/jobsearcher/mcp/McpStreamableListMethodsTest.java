package com.jobsearcher.mcp;

import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import org.apache.catalina.Context;
import org.apache.catalina.Wrapper;
import org.apache.catalina.startup.Tomcat;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression test: after initialize + notifications/initialized, POST /mcp must answer
 * resources/list, resources/templates/list and prompts/list immediately instead of leaving the
 * response stream open (mcp-core 2.0.0 never closes the stream for unregistered methods).
 */
class McpStreamableListMethodsTest {

    private static final String MCP_ENDPOINT = "/mcp";
    private static final String SESSION_HEADER = "mcp-session-id";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    private static final int HTTP_OK = 200;
    private static final int HTTP_ACCEPTED = 202;
    private static final String PROTOCOL_VERSION = "2025-03-26";

    private Tomcat tomcat;
    private McpSyncServer mcpServer;
    private HttpClient httpClient;
    private URI endpoint;

    @BeforeEach
    void startServer() throws Exception {
        HttpServletStreamableServerTransportProvider transport = HttpServletStreamableServerTransportProvider.builder()
                .mcpEndpoint(MCP_ENDPOINT)
                .build();
        mcpServer = McpServer.sync(transport)
                .serverInfo("job-searcher-test", "0.0.0")
                .capabilities(ExtensionMcpConfig.serverCapabilities())
                .build();

        tomcat = new Tomcat();
        tomcat.setPort(0);
        tomcat.setBaseDir(Files.createTempDirectory("mcp-tomcat").toString());
        Context context = tomcat.addContext("", new File(".").getAbsolutePath());
        Wrapper wrapper = Tomcat.addServlet(context, "mcp", transport);
        wrapper.setAsyncSupported(true);
        context.addServletMappingDecoded(MCP_ENDPOINT, "mcp");
        tomcat.getConnector();
        tomcat.start();

        endpoint = URI.create("http://localhost:" + tomcat.getConnector().getLocalPort() + MCP_ENDPOINT);
        httpClient = HttpClient.newBuilder().connectTimeout(REQUEST_TIMEOUT).build();
    }

    @AfterEach
    void stopServer() throws Exception {
        if (mcpServer != null) {
            mcpServer.close();
        }
        if (tomcat != null) {
            tomcat.stop();
            tomcat.destroy();
        }
    }

    @Test
    void listMethodsRespondImmediatelyAfterInitialize() throws Exception {
        HttpResponse<String> init = post(null, """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"%s",
                "capabilities":{},"clientInfo":{"name":"test","version":"1"}}}""".formatted(PROTOCOL_VERSION));
        assertEquals(HTTP_OK, init.statusCode());
        String sessionId = init.headers().firstValue(SESSION_HEADER).orElse(null);
        assertNotNull(sessionId, "initialize must return a session id");

        HttpResponse<String> initialized = post(sessionId,
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
        assertEquals(HTTP_ACCEPTED, initialized.statusCode());

        assertEmptyListResult(post(sessionId,
                "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"resources/list\",\"params\":{}}"), "\"resources\":[]");
        assertEmptyListResult(post(sessionId,
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"resources/templates/list\",\"params\":{}}"),
                "\"resourceTemplates\":[]");
        assertEmptyListResult(post(sessionId,
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"prompts/list\",\"params\":{}}"), "\"prompts\":[]");
    }

    private static void assertEmptyListResult(HttpResponse<String> response, String expectedFragment) {
        assertEquals(HTTP_OK, response.statusCode());
        String body = response.body();
        assertTrue(body.contains(expectedFragment), () -> "unexpected body: " + body);
        assertFalse(body.contains("\"error\""), () -> "unexpected error: " + body);
    }

    /**
     * Bounds the whole exchange, body included: HttpRequest#timeout only covers the headers, and the
     * bug sends headers + the error event but never ends the SSE body. Fails with TimeoutException.
     */
    private HttpResponse<String> post(String sessionId, String json) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (sessionId != null) {
            builder.header(SESSION_HEADER, sessionId);
        }
        return httpClient.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString())
                .get(REQUEST_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    }
}
