package com.jobsearcher.mcp;

import com.jobsearcher.service.ExtensionDebugCommandService;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Checks the argument → wire-payload mapping of the browser_* tools against a test double of the command queue. */
class UniversalBrowserMcpToolsTest {

    private static final String TARGET_ID = "n1";
    private static final String OPTION_TEXT = "Kraków, Poland";
    private static final int TAB_ID = 42;
    private static final int REQUESTED_NAVIGATION_WAIT_MS = 60_000;
    private static final int MAX_NAVIGATION_WAIT_MS = 15_000;
    private static final long DEFAULT_TIMEOUT_SECONDS = 30;
    private static final long AUTOCOMPLETE_EXTRA_SECONDS = 10;

    private ExtensionDebugCommandService commandService;
    private UniversalBrowserMcpTools tools;

    @BeforeEach
    void setUp() {
        commandService = mock(ExtensionDebugCommandService.class);
        when(commandService.isExtensionConnected()).thenReturn(true);
        when(commandService.enqueueAndWait(anyString(), any(), anyLong()))
                .thenReturn(CompletableFuture.completedFuture(Map.of("ok", true)));
        tools = new UniversalBrowserMcpTools(commandService, mock(HostPathResolver.class));
    }

    @Test
    void exposesTabManagementTools() {
        assertThat(tools.all()).extracting(spec -> spec.tool().name())
                .contains("browser_list_tabs", "browser_switch_tab");
    }

    @Test
    void listTabsSendsItsOwnCommand() {
        assertThat(call("browser_list_tabs", Map.of()).isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(sentPayload("BROWSER_LIST_TABS")).isEmpty();
    }

    @Test
    void switchTabSendsTheTabId() {
        call("browser_switch_tab", Map.of("tabId", TAB_ID));
        assertThat(sentPayload("BROWSER_SWITCH_TAB")).containsEntry("tabId", TAB_ID);
    }

    @Test
    void pageLevelToolsForwardAnExplicitTabId() {
        call("browser_click", Map.of("selector", "#go", "tabId", TAB_ID));
        call("browser_evaluate", Map.of("script", "1", "tabId", TAB_ID));
        call("browser_fill_form", Map.of("fields", java.util.List.of(Map.of("selector", "#a", "value", "x")), "tabId", TAB_ID));
        assertThat(sentPayload("BROWSER_CLICK")).containsEntry("tabId", TAB_ID);
        assertThat(sentPayload("BROWSER_EVALUATE")).containsEntry("tabId", TAB_ID);
        assertThat(sentPayload("BROWSER_FILL_FORM")).containsEntry("tabId", TAB_ID);
    }

    @Test
    void pageLevelToolsOmitTabIdWhenNotGiven() {
        call("browser_click", Map.of("selector", "#go"));
        assertThat(sentPayload("BROWSER_CLICK")).doesNotContainKey("tabId");
    }

    @Test
    void readPageForwardsIncludeHiddenFieldsWhenTrue() {
        call("browser_read_page", Map.of("mode", "interactive", "includeHiddenFields", true));
        assertThat(sentPayload("BROWSER_READ_PAGE")).containsEntry("includeHiddenFields", true);
    }

    @Test
    void readPageOmitsIncludeHiddenFieldsByDefault() {
        call("browser_read_page", Map.of("mode", "interactive"));
        assertThat(sentPayload("BROWSER_READ_PAGE")).doesNotContainKey("includeHiddenFields");
    }

    @Test
    void switchTabRejectsAMissingTabId() {
        assertThat(call("browser_switch_tab", Map.of()).isError()).isTrue();
        verify(commandService, never()).enqueueAndWait(anyString(), any(), anyLong());
    }

    @Test
    void selectOptionAcceptsTargetIdLikeTheOtherTools() {
        McpSchema.CallToolResult result = call("browser_select_option", Map.of("targetId", TARGET_ID, "label", "Poland"));
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(sentPayload("BROWSER_SELECT")).containsEntry("targetId", TARGET_ID).containsEntry("label", "Poland");
        assertThat(schemaProperties("browser_select_option")).containsKeys("targetId", "selector");
        assertThat((List<?>) spec("browser_select_option").tool().inputSchema().get("required")).isEmpty();
    }

    @Test
    void selectOptionStillRequiresATargetAndAnOption() {
        assertThat(call("browser_select_option", Map.of("label", "Poland")).isError()).isTrue();
        assertThat(call("browser_select_option", Map.of("targetId", TARGET_ID)).isError()).isTrue();
        verify(commandService, never()).enqueueAndWait(anyString(), any(), anyLong());
    }

    @Test
    void clickCapsTheNavigationWait() {
        call("browser_click", Map.of("text", "Apply", "waitForNavigationMs", REQUESTED_NAVIGATION_WAIT_MS));
        assertThat(sentPayload("BROWSER_CLICK")).containsEntry("waitForNavigationMs", MAX_NAVIGATION_WAIT_MS);
    }

    @Test
    void clickLeavesTheNavigationWaitToTheExtensionByDefault() {
        call("browser_click", Map.of("text", "Apply"));
        assertThat(sentPayload("BROWSER_CLICK")).doesNotContainKey("waitForNavigationMs");
    }

    @Test
    void typeForwardsAutocompleteOptionsOnlyWhenSet() {
        call("browser_type", Map.of("targetId", TARGET_ID, "value", "Krak", "clickOptionText", OPTION_TEXT));
        assertThat(sentPayload("BROWSER_TYPE")).containsEntry("clickOptionText", OPTION_TEXT).doesNotContainKey("typeSlowly");
    }

    @Test
    @SuppressWarnings("unchecked")
    void fillFormForwardsAutocompleteOptionsAndExtendsTheTimeout() {
        call("browser_fill_form", Map.of("fields", List.of(
                Map.of("targetId", TARGET_ID, "value", "Krak", "clickOptionText", OPTION_TEXT),
                Map.of("selector", "#email", "value", "a@b.c"))));

        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Long> timeout = ArgumentCaptor.forClass(Long.class);
        verify(commandService).enqueueAndWait(eq("BROWSER_FILL_FORM"), payload.capture(), timeout.capture());
        List<Map<String, Object>> fields = (List<Map<String, Object>>) payload.getValue().get("fields");
        assertThat(fields.get(0)).containsEntry("clickOptionText", OPTION_TEXT);
        assertThat(fields.get(1)).doesNotContainKeys("clickOptionText", "typeSlowly");
        assertThat(timeout.getValue()).isEqualTo(DEFAULT_TIMEOUT_SECONDS + AUTOCOMPLETE_EXTRA_SECONDS);
    }

    private McpServerFeatures.SyncToolSpecification spec(String name) {
        return tools.all().stream().filter(s -> s.tool().name().equals(name)).findFirst().orElseThrow();
    }

    private McpSchema.CallToolResult call(String name, Map<String, Object> arguments) {
        return spec(name).callHandler().apply(null, new McpSchema.CallToolRequest(name, arguments));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> sentPayload(String wireName) {
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(commandService).enqueueAndWait(eq(wireName), payload.capture(), anyLong());
        return payload.getValue();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> schemaProperties(String name) {
        return (Map<String, Object>) spec(name).tool().inputSchema().get("properties");
    }
}
