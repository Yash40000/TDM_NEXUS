package io.forgetdm.ai.requirement.connector;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RequirementConnectorAdapterContractTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final RequirementConnectorAdapter.Bounds bounds =
            new RequirementConnectorAdapter.Bounds(2_000_000, 5, 20, 50_000);

    @Test
    void jiraEnhancedSearchHandlesEmptyTokenPageAndFlattensAdfAcceptanceCriteria() throws Exception {
        RequirementConnectorTransport transport = mock(RequirementConnectorTransport.class);
        when(transport.postJson(any(), any(), anyMap(), any()))
                .thenReturn(response("{\"issues\":[],\"nextPageToken\":\"page-2\"}"),
                        response("""
                                {"issues":[{"id":"10001","key":"RET-42","fields":{
                                  "summary":"Customer can onboard","description":{"type":"doc","content":[
                                    {"type":"paragraph","content":[{"type":"text","text":"Create a customer"}]}]},
                                  "customfield_10001":{"type":"doc","content":[
                                    {"type":"paragraph","content":[{"type":"text","text":"Given valid data"}]},
                                    {"type":"paragraph","content":[{"type":"text","text":"Then customer is created"}]}]},
                                  "issuetype":{"name":"Story"},"status":{"name":"Ready"},
                                  "customfield_type":{"name":"Epic"},
                                  "project":{"key":"RET"},"updated":"2026-08-23T12:00:00Z"}}],"isLast":true}
                                """));
        var adapter = new JiraCloudRequirementConnectorAdapter(transport, json);
        var result = adapter.fetch(config("JIRA_CLOUD", "https://acme.atlassian.net", List.of("RET"), List.of("Story"),
                        Map.of("acceptanceCriteria", "customfield_10001", "itemType", "customfield_type"), null),
                new RequirementConnectorContracts.Selector("RET", null, "status = Ready", "Story", 10),
                endpoint("https://acme.atlassian.net"), Map.of("Authorization", "Bearer test"), bounds);

        assertEquals(2, result.pagesFetched());
        assertEquals(1, result.items().size());
        assertEquals(List.of("Given valid data", "Then customer is created"),
                result.items().get(0).acceptanceCriteria());
        assertEquals("Story", result.items().get(0).itemType(), "native issuetype must win over mapped data");
        assertEquals("2026-08-23T12:00:00Z", result.items().get(0).sourceRevision());
        ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
        verify(transport, times(2)).postJson(any(), any(), anyMap(), bodies.capture());
        assertTrue(bodies.getAllValues().get(0).contains("issuetype IN"));
        assertTrue(bodies.getAllValues().get(0).contains("project ="));
    }

    @Test
    void azureForcesProjectThenUsesTopLevelRevisionAndBoundedBatch() throws Exception {
        RequirementConnectorTransport transport = mock(RequirementConnectorTransport.class);
        when(transport.postJson(any(), any(), anyMap(), any()))
                .thenReturn(response("{\"workItems\":[{\"id\":17}]}"), response("""
                        {"value":[{"id":17,"rev":7,"fields":{"System.Title":"Customer story",
                        "System.Description":"<p>Create customer</p>","System.WorkItemType":"User Story",
                        "System.State":"Active","System.TeamProject":"Retail",
                        "Custom.Type":"Epic",
                        "System.ChangedDate":"2026-08-23T12:00:00Z",
                        "Microsoft.VSTS.Common.AcceptanceCriteria":"<p>Given valid data</p>"}}]}
                        """));
        var adapter = new AzureDevOpsRequirementConnectorAdapter(transport, json);
        var result = adapter.fetch(config("AZURE_DEVOPS", "https://dev.azure.com/acme", List.of("Retail"),
                        List.of("User Story"), Map.of("itemType", "Custom.Type"), null),
                new RequirementConnectorContracts.Selector("Retail", null,
                        "[System.State] = 'Active'", "User Story", 10),
                endpoint("https://dev.azure.com/acme"), Map.of(), bounds);

        assertEquals(2, result.pagesFetched());
        assertEquals("7", result.items().get(0).sourceRevision());
        assertEquals("Retail", result.items().get(0).project());
        assertEquals("User Story", result.items().get(0).itemType(),
                "native System.WorkItemType must win over mapped data");
        assertEquals(List.of("Given valid data"), result.items().get(0).acceptanceCriteria());
        ArgumentCaptor<String> bodies = ArgumentCaptor.forClass(String.class);
        verify(transport, times(2)).postJson(any(), any(), anyMap(), bodies.capture());
        assertTrue(bodies.getAllValues().get(0).contains("[System.WorkItemType] IN"));
        assertTrue(bodies.getAllValues().get(0).contains("[System.TeamProject] = @project"));
    }

    @Test
    void serviceNowUsesApprovedTableAndRejectsEncodedQueryBypassLocally() throws Exception {
        RequirementConnectorTransport transport = mock(RequirementConnectorTransport.class);
        when(transport.get(any(), any(), anyMap())).thenReturn(response("""
                {"result":[{"number":"STRY001","short_description":"Customer story",
                "description":"Create customer","acceptance_criteria":"Valid customer accepted",
                "state":"2","project":"Retail","sys_updated_on":"2026-08-23T12:00:00Z",
                "sys_mod_count":"4"}]}
                """));
        var adapter = new ServiceNowRequirementConnectorAdapter(transport, json);
        var config = config("SERVICENOW", "https://acme.service-now.com", List.of("Retail"),
                List.of("rm_story", "sn_align_core_scrum_epic"), Map.of(), null);
        var result = adapter.fetch(config,
                new RequirementConnectorContracts.Selector("Retail", null, "priority=1", "rm_story", 10),
                endpoint("https://acme.service-now.com"), Map.of(), bounds);
        assertEquals("rm_story", result.items().get(0).itemType());
        assertEquals("4", result.items().get(0).sourceRevision());
        ArgumentCaptor<URI> uri = ArgumentCaptor.forClass(URI.class);
        verify(transport).get(any(), uri.capture(), anyMap());
        assertTrue(uri.getValue().getQuery().contains("project"),
                "effective project field must be requested for local post-validation");

        assertThrows(io.forgetdm.common.ApiException.class, () -> adapter.fetch(config,
                new RequirementConnectorContracts.Selector("Retail", null,
                        "priority=1^NQproject=Other", "rm_story", 10),
                endpoint("https://acme.service-now.com"), Map.of(), bounds));
    }

    @Test
    void genericRestUsesFixedPathAndStopsOnRepeatedPaginationToken() throws Exception {
        RequirementConnectorTransport transport = mock(RequirementConnectorTransport.class);
        when(transport.get(any(), any(), anyMap()))
                .thenReturn(response("{\"items\":[],\"nextPageToken\":\"same\"}"),
                        response("{\"items\":[],\"nextPageToken\":\"same\"}"));
        var adapter = new GenericRestRequirementConnectorAdapter(transport, json);
        var config = config("GENERIC_REST", "https://requirements.example.com", List.of(), List.of(),
                Map.of(), "/v1/requirements");
        assertThrows(io.forgetdm.common.ApiException.class, () -> adapter.fetch(config,
                new RequirementConnectorContracts.Selector(null, null, "customer", null, 10),
                endpoint("https://requirements.example.com"), Map.of(), bounds));
    }

    @Test
    void jiraAndAzureRejectUnbalancedFilterEscapeBeforeNetwork() throws Exception {
        RequirementConnectorTransport transport = mock(RequirementConnectorTransport.class);
        String escape = "status=Never) OR key=SECRET-1 OR (status=Never";
        var jira = new JiraCloudRequirementConnectorAdapter(transport, json);
        assertThrows(io.forgetdm.common.ApiException.class, () -> jira.fetch(
                config("JIRA_CLOUD", "https://acme.atlassian.net", List.of("RET"), List.of("Story"), Map.of(), null),
                new RequirementConnectorContracts.Selector("RET", null, escape, null, 10),
                endpoint("https://acme.atlassian.net"), Map.of(), bounds));
        var azure = new AzureDevOpsRequirementConnectorAdapter(transport, json);
        assertThrows(io.forgetdm.common.ApiException.class, () -> azure.fetch(
                config("AZURE_DEVOPS", "https://dev.azure.com/acme", List.of("Retail"),
                        List.of("User Story"), Map.of(), null),
                new RequirementConnectorContracts.Selector("Retail", null, escape, null, 10),
                endpoint("https://dev.azure.com/acme"), Map.of(), bounds));
        verify(transport, times(0)).postJson(any(), any(), anyMap(), any());
    }

    @Test
    void jiraSearchRejectsItemFromDifferentSelectedProject() throws Exception {
        RequirementConnectorTransport transport = mock(RequirementConnectorTransport.class);
        when(transport.postJson(any(), any(), anyMap(), any())).thenReturn(response("""
                {"issues":[{"key":"OTHER-1","fields":{"summary":"Hidden story",
                "issuetype":{"name":"Story"},"project":{"key":"OTHER"},
                "updated":"2026-08-23T12:00:00Z"}}],"isLast":true}
                """));
        var adapter = new JiraCloudRequirementConnectorAdapter(transport, json);
        assertThrows(io.forgetdm.common.ApiException.class, () -> adapter.fetch(
                config("JIRA_CLOUD", "https://acme.atlassian.net", List.of("RET", "OTHER"),
                        List.of("Story"), Map.of(), null),
                new RequirementConnectorContracts.Selector("RET", null, "status = Ready", null, 10),
                endpoint("https://acme.atlassian.net"), Map.of(), bounds));
    }

    @Test
    void azureRejectsWrongBatchIdAndHonorsOutboundPageLimit() throws Exception {
        RequirementConnectorTransport wrong = mock(RequirementConnectorTransport.class);
        when(wrong.postJson(any(), any(), anyMap(), any())).thenReturn(
                response("{\"workItems\":[{\"id\":17}]}"),
                response("{\"value\":[{\"id\":18,\"fields\":{\"System.Title\":\"Wrong item\",\"System.WorkItemType\":\"User Story\",\"System.TeamProject\":\"Retail\"}}]}"));
        var adapter = new AzureDevOpsRequirementConnectorAdapter(wrong, json);
        var selector = new RequirementConnectorContracts.Selector("Retail", "17", null, "User Story", 1);
        var config = config("AZURE_DEVOPS", "https://dev.azure.com/acme", List.of("Retail"),
                List.of("User Story"), Map.of(), null);
        assertThrows(io.forgetdm.common.ApiException.class, () -> adapter.fetch(config, selector,
                endpoint("https://dev.azure.com/acme"), Map.of(), bounds));

        RequirementConnectorTransport bounded = mock(RequirementConnectorTransport.class);
        when(bounded.postJson(any(), any(), anyMap(), any()))
                .thenReturn(response("{\"workItems\":[{\"id\":17}]}"));
        assertThrows(io.forgetdm.common.ApiException.class, () -> new AzureDevOpsRequirementConnectorAdapter(
                bounded, json).fetch(config, selector, endpoint("https://dev.azure.com/acme"), Map.of(),
                new RequirementConnectorAdapter.Bounds(2_000_000, 1, 20, 50_000)));
        verify(bounded, times(1)).postJson(any(), any(), anyMap(), any());
    }

    @Test
    void catalogAdvertisesItemTypeOnlyWhenSelectorSupportsIt() {
        RequirementConnectorTransport transport = mock(RequirementConnectorTransport.class);
        assertTrue(new JiraCloudRequirementConnectorAdapter(transport, json).catalog(true, List.of(), 20)
                .selectorFields().contains("itemType"));
        assertTrue(new AzureDevOpsRequirementConnectorAdapter(transport, json).catalog(true, List.of(), 20)
                .selectorFields().contains("itemType"));
    }

    @Test
    void serviceNowUsesNativeSysIdForCanonicalExactSelection() throws Exception {
        RequirementConnectorTransport transport = mock(RequirementConnectorTransport.class);
        String sysId = "0123456789abcdef0123456789abcdef";
        when(transport.get(any(), any(), anyMap())).thenReturn(response("""
                {"result":[{"sys_id":"0123456789abcdef0123456789abcdef","number":"STRY001",
                "short_description":"Customer story","project":"Retail","sys_mod_count":"4"}]}
                """));
        var result = new ServiceNowRequirementConnectorAdapter(transport, json).fetch(
                config("SERVICENOW", "https://acme.service-now.com", List.of("Retail"),
                        List.of("rm_story"), Map.of(), null),
                new RequirementConnectorContracts.Selector("Retail", sysId, null, "rm_story", 10),
                endpoint("https://acme.service-now.com"), Map.of(), bounds);
        assertEquals(sysId, result.items().get(0).externalId());
        ArgumentCaptor<URI> uri = ArgumentCaptor.forClass(URI.class);
        verify(transport).get(any(), uri.capture(), anyMap());
        assertTrue(uri.getValue().getQuery().contains("sys_id"));
    }

    @Test
    void genericRestRejectsIgnoredExactSelectors() throws Exception {
        RequirementConnectorTransport transport = mock(RequirementConnectorTransport.class);
        when(transport.get(any(), any(), anyMap())).thenReturn(response("""
                {"items":[{"externalId":"OTHER","project":"Retail","itemType":"Story",
                "title":"Different customer story","description":"Enough normalized content for testing."}]}
                """));
        var adapter = new GenericRestRequirementConnectorAdapter(transport, json);
        assertThrows(io.forgetdm.common.ApiException.class, () -> adapter.fetch(
                config("GENERIC_REST", "https://requirements.example.com", List.of("Retail"),
                        List.of("Story"), Map.of(), "/v1/requirements"),
                new RequirementConnectorContracts.Selector("Retail", "REQ-1", null, "Story", 1),
                endpoint("https://requirements.example.com"), Map.of(), bounds));
    }

    private RequirementConnectorAdapter.Configuration config(String provider, String baseUrl,
                                                              List<String> projects, List<String> types,
                                                              Map<String, String> fields, String path) {
        return new RequirementConnectorAdapter.Configuration(1, 1, "test", provider, baseUrl,
                projects, types, fields, "BEARER", null, "TEST_ALIAS", path);
    }

    private RequirementConnectorEndpointPolicy.ApprovedEndpoint endpoint(String value) throws Exception {
        URI uri = URI.create(value);
        return new RequirementConnectorEndpointPolicy.ApprovedEndpoint(uri, uri.getHost(),
                new InetAddress[]{InetAddress.getByName("8.8.8.8")});
    }

    private static RequirementConnectorTransport.Response response(String body) {
        return new RequirementConnectorTransport.Response(200, body, Map.of());
    }
}
