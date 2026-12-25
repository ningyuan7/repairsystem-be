package com.gaofeng.repair.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 校验 contracts/agent/ 下的契约文件齐全且满足 19-agent-v1-contracts.md 规范。
 */
class AgentContractsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path CONTRACTS_DIR = Path.of("contracts", "agent");

    @Test
    void contractFilesShouldExistAndBeValidJson() throws Exception {
        List<String> requiredFiles = List.of(
                "README.md",
                "frontend-openapi.json",
                "java-python-openapi.json",
                "tools.schema.json"
        );
        for (String file : requiredFiles) {
            Path path = CONTRACTS_DIR.resolve(file);
            assertTrue(Files.exists(path), "缺少契约文件: " + path);
            if (file.endsWith(".json")) {
                JsonNode root = MAPPER.readTree(Files.readString(path));
                assertNotNull(root);
                assertTrue(root.isObject(), file + " 根节点必须为 JSON Object");
            }
        }
    }

    @Test
    void frontendOpenApiShouldDefineAllSixEndpointsAndSevenSseEvents() throws Exception {
        JsonNode root = MAPPER.readTree(Files.readString(CONTRACTS_DIR.resolve("frontend-openapi.json")));
        assertEquals("3.0.3", root.path("openapi").asText());
        assertEquals("/api/v1/agent", root.path("servers").get(0).path("url").asText());

        JsonNode paths = root.path("paths");
        assertTrue(paths.path("/sessions").has("post"));
        assertTrue(paths.path("/sessions/{id}").has("get"));
        assertTrue(paths.path("/sessions/{id}").has("delete"));
        assertTrue(paths.path("/sessions/{id}/events").has("get"));
        assertTrue(paths.path("/sessions/{id}/messages").has("post"));
        assertTrue(paths.path("/proposals/{id}/decide").has("post"));

        assertTrue(paths.path("/sessions/{id}/messages").path("post").path("responses").has("202"),
                "发消息端点必须返回 202");

        JsonNode schemas = root.path("components").path("schemas");
        for (String sseSchema : List.of(
                "SseTokenEvent",
                "SseToolCallEvent",
                "SseToolResultEvent",
                "SseProposalEvent",
                "SseAwaitingDecisionEvent",
                "SseDoneEvent",
                "SseErrorEvent"
        )) {
            assertTrue(schemas.has(sseSchema), "缺少 SSE 事件 schema: " + sseSchema);
        }

        JsonNode proposal = schemas.path("Proposal");
        Set<String> proposalRequired = new HashSet<>();
        proposal.path("required").forEach(n -> proposalRequired.add(n.asText()));
        assertTrue(proposalRequired.containsAll(List.of(
                "proposal_id", "kind", "ticket_id", "summary", "recommendation", "rationale", "confidence", "expires_at"
        )));

        JsonNode rationaleItem = schemas.path("ProposalRationaleItem");
        Set<String> rationaleRequired = new HashSet<>();
        rationaleItem.path("required").forEach(n -> rationaleRequired.add(n.asText()));
        assertTrue(rationaleRequired.containsAll(List.of("claim", "evidence")),
                "每条建议理由必须强制包含 claim 和 evidence");
    }

    @Test
    void javaPythonOpenApiShouldDefineControlAndToolEndpoints() throws Exception {
        JsonNode root = MAPPER.readTree(Files.readString(CONTRACTS_DIR.resolve("java-python-openapi.json")));
        assertEquals("3.0.3", root.path("openapi").asText());

        JsonNode paths = root.path("paths");
        assertTrue(paths.path("/v1/sessions/{id}/messages").has("post"));
        assertTrue(paths.path("/v1/sessions/{id}/resume").has("post"));
        assertTrue(paths.path("/v1/sessions/{id}/cancel").has("post"));
        assertTrue(paths.path("/health").has("get"));
        assertTrue(paths.path("/internal/agent/tools/{tool}").has("post"));

        JsonNode errorCodes = root.path("components").path("schemas").path("ToolErrorCode").path("enum");
        Set<String> codes = new HashSet<>();
        errorCodes.forEach(n -> codes.add(n.asText()));
        assertEquals(Set.of(
                "INVALID_ARGUMENT",
                "NOT_FOUND",
                "FORBIDDEN",
                "RATE_LIMITED",
                "TIMEOUT",
                "UPSTREAM_ERROR"
        ), codes);
    }

    @Test
    void toolsSchemaShouldDefineNineReadOnlyToolsWithoutAsOfArgument() throws Exception {
        JsonNode root = MAPPER.readTree(Files.readString(CONTRACTS_DIR.resolve("tools.schema.json")));
        JsonNode tools = root.path("tools");
        assertTrue(tools.isArray());
        assertEquals(9, tools.size(), "工具清单必须包含 9 个只读工具");

        Set<String> step3Tools = new HashSet<>();
        Set<String> step7Tools = new HashSet<>();

        for (JsonNode tool : tools) {
            String name = tool.path("name").asText();
            assertFalse(name.isBlank());
            assertTrue(tool.path("read_only").asBoolean(false), "工具必须只读: " + name);
            assertFalse(tool.path("description").asText().isBlank(), "工具缺少 description: " + name);

            String phase = tool.path("phase").asText();
            if ("step3".equals(phase)) {
                step3Tools.add(name);
            } else if ("step7".equals(phase)) {
                step7Tools.add(name);
            } else {
                fail("工具 phase 非法: " + name + " -> " + phase);
            }

            JsonNode inputSchema = tool.path("input_schema");
            assertEquals("object", inputSchema.path("type").asText(), "工具入参必须为 object: " + name);
            assertFalse(inputSchema.path("additionalProperties").asBoolean(true),
                    "工具入参必须禁用 additionalProperties: " + name);
            assertFalse(inputSchema.path("properties").has("asOf"),
                    "asOf 必须放在 agent 令牌中，不得出现在工具入参: " + name);
        }

        assertEquals(Set.of(
                "get_ticket",
                "get_ticket_timeline",
                "get_asset_history",
                "get_procurement_status",
                "get_engineer_load",
                "list_my_tickets",
                "get_shipment"
        ), step3Tools, "第 3-5 步必须恰好包含前 7 个工具");

        assertEquals(Set.of(
                "get_after_sales",
                "get_warranty"
        ), step7Tools, "第 6-7 步必须恰好补充 2 个售后工具");
    }

    @Test
    void nginxTemplatesShouldBlockExternalAccessToInternalAgentTools() throws Exception {
        var rule = java.util.regex.Pattern.compile("location\\s+\\^~\\s+/internal/agent/tools/\\s*\\{\\s*return\\s+403;\\s*}");
        for (Path tpl : List.of(
                Path.of("deploy", "ubuntu22", "nginx.conf.example"),
                Path.of("deploy", "ubuntu22", "nginx-ip.conf.example")
        )) {
            assertTrue(Files.exists(tpl), "缺少 Nginx 配置模板: " + tpl);
            String content = Files.readString(tpl);
            assertTrue(rule.matcher(content).find(),
                    tpl + " 必须显式配置 location ^~ /internal/agent/tools/ { return 403; } 以阻断外网直访内部工具网关");
        }
    }
}
