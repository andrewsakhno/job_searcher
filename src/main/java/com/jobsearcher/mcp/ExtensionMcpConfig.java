package com.jobsearcher.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobsearcher.service.ExtensionDebugCommandService;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;

/**
 * Exposes an MCP (Model Context Protocol) server on the existing embedded Tomcat, alongside every
 * {@code @RestController} endpoint, at {@code POST/GET /mcp} (Streamable HTTP transport — see
 * {@code .mcp.json}'s {@code job-searcher} entry). This lets an MCP client (Claude Code itself) drive
 * debugging tools that reach into the Chrome extension, rather than only the candidate manually
 * clicking through the side panel. A plain {@code ServletRegistrationBean} wrapping a raw
 * {@link HttpServletStreamableServerTransportProvider} is used instead of pulling in Spring AI's MCP
 * starter — this app's Spring Boot 3.3.5 predates Spring AI 2.0's minimum version, and the SDK's own
 * docs recommend this exact registration for a plain Spring Web app.
 */
@Configuration
public class ExtensionMcpConfig {

    private static final String MCP_ENDPOINT = "/mcp";
    private static final long LINKEDIN_DEBUG_TIMEOUT_SECONDS = 20;

    @Bean
    public HttpServletStreamableServerTransportProvider mcpTransportProvider() {
        return HttpServletStreamableServerTransportProvider.builder()
                .mcpEndpoint(MCP_ENDPOINT)
                .build();
    }

    @Bean
    public ServletRegistrationBean<HttpServletStreamableServerTransportProvider> mcpServlet(
            HttpServletStreamableServerTransportProvider transportProvider) {
        ServletRegistrationBean<HttpServletStreamableServerTransportProvider> registration =
                new ServletRegistrationBean<>(transportProvider, MCP_ENDPOINT);
        registration.setAsyncSupported(true);
        registration.setLoadOnStartup(1);
        return registration;
    }

    @Bean(destroyMethod = "close")
    public McpSyncServer mcpSyncServer(HttpServletStreamableServerTransportProvider transportProvider,
                                        ExtensionDebugCommandService debugCommandService) {
        McpSyncServer server = McpServer.sync(transportProvider)
                .serverInfo("job-searcher", "0.1.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
                .build();
        server.addTool(linkedinDebugScrapeTool(debugCommandService));
        return server;
    }

    /**
     * The one tool this server exposes for now: asks whichever LinkedIn messaging tab the candidate
     * currently has the side panel open on to re-run {@code content.js#scrapeLinkedInChat} plus extra
     * selector-count/sample diagnostics ({@code content.js}'s {@code DEBUG_SCRAPE_LINKEDIN_CHAT}
     * handler), and returns the raw JSON. Blocks up to {@link #LINKEDIN_DEBUG_TIMEOUT_SECONDS} for the
     * side panel's poll loop ({@code sidepanel.js}) to pick the command up and report back — a timeout
     * almost always means no side panel is currently open and polling.
     */
    private McpServerFeatures.SyncToolSpecification linkedinDebugScrapeTool(ExtensionDebugCommandService debugCommandService) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name("linkedin_debug_scrape")
                .description("Debugs the Chrome extension's LinkedIn chat scraper (chrome-extension/content.js#scrapeLinkedInChat). "
                        + "Requires the extension's side panel to be open in Chrome on a LinkedIn messaging conversation tab "
                        + "(https://www.linkedin.com/messaging/thread/...) - it asks that tab to re-run the scrape and reports "
                        + "back selector match counts (real LinkedIn class vs. the generic fallback), the parsed messages, and a "
                        + "sample of raw matched elements, so a scraping failure (e.g. 'No messages found') can be diagnosed "
                        + "without needing separate browser automation.")
                .inputSchema(Map.of("type", "object", "properties", Map.of(), "additionalProperties", false))
                .build();
        ObjectMapper objectMapper = new ObjectMapper();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    try {
                        Map<String, Object> result = debugCommandService
                                .enqueueAndWait("SCRAPE_LINKEDIN_CHAT_DEBUG", LINKEDIN_DEBUG_TIMEOUT_SECONDS)
                                .get();
                        String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(result);
                        return McpSchema.CallToolResult.builder().addTextContent(json).build();
                    } catch (ExecutionException e) {
                        boolean timedOut = e.getCause() instanceof TimeoutException;
                        return McpSchema.CallToolResult.builder()
                                .isError(true)
                                .addTextContent(timedOut
                                        ? "No response from the extension within " + LINKEDIN_DEBUG_TIMEOUT_SECONDS
                                                + "s. Is the side panel open in Chrome on a LinkedIn messaging conversation tab?"
                                        : "Failed: " + e.getCause())
                                .build();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return McpSchema.CallToolResult.builder().isError(true).addTextContent("Interrupted").build();
                    } catch (Exception e) {
                        return McpSchema.CallToolResult.builder().isError(true)
                                .addTextContent("Failed: " + e.getMessage()).build();
                    }
                })
                .build();
    }
}
