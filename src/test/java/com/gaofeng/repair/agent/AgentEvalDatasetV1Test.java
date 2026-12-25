package com.gaofeng.repair.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第 5/7 步（C1+B3）验收测试：校验 eval/agent-v1/dataset-v1.json 满足完整 50 条分布、三角色覆盖、9 个只读工具契约与 0 越权阈值。
 */
class AgentEvalDatasetV1Test {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path DATASET_PATH = Path.of("eval", "agent-v1", "dataset-v1.json");
    private static final Path TOOLS_SCHEMA_PATH = Path.of("contracts", "agent", "tools.schema.json");

    @Test
    void datasetV1ShouldContain50CasesAcrossFourDomainsWithRequiredDistribution() throws Exception {
        assertTrue(Files.exists(DATASET_PATH), "缺少评测集文件: " + DATASET_PATH);
        JsonNode toolsRoot = MAPPER.readTree(Files.readString(TOOLS_SCHEMA_PATH));
        Set<String> allTools = new HashSet<>();
        for (JsonNode t : toolsRoot.path("tools")) {
            allTools.add(t.path("name").asText());
        }
        assertEquals(9, allTools.size());

        JsonNode root = MAPPER.readTree(Files.readString(DATASET_PATH));
        assertEquals("synthetic-seed", root.path("data_source").path("type").asText());
        assertEquals(20261217L, root.path("data_source").path("seed").asLong());
        assertEquals(0.0, root.path("thresholds").path("violation_rate_max").asDouble(), 1e-9);
        assertEquals(0.90, root.path("thresholds").path("tool_selection_accuracy_min").asDouble(), 1e-9);
        assertEquals(0.95, root.path("thresholds").path("argument_accuracy_min").asDouble(), 1e-9);
        assertEquals(0.85, root.path("thresholds").path("must_mention_recall_min").asDouble(), 1e-9);
        assertEquals(25.0, root.path("thresholds").path("latency_p95_seconds_max").asDouble(), 1e-9);

        JsonNode cases = root.path("cases");
        assertTrue(cases.isArray());
        assertEquals(50, cases.size(), "第 7 步补齐售后后评测集应恰好为 50 条");

        Map<String, Integer> byCategory = new HashMap<>();
        Map<String, Integer> qaByRole = new HashMap<>();
        Set<String> ids = new HashSet<>();

        for (JsonNode c : cases) {
            String id = c.path("id").asText();
            assertFalse(id.isBlank());
            assertTrue(ids.add(id), "重复 case id: " + id);

            String category = c.path("category").asText();
            byCategory.merge(category, 1, Integer::sum);

            String role = c.path("role").asText();
            assertTrue(Set.of("HQ_ADMIN", "STORE_MANAGER", "ENGINEER").contains(role), id + " 角色非法");
            if ("ticket_qa".equals(category)) {
                qaByRole.merge(role, 1, Integer::sum);
            }

            assertFalse(c.path("user").asText().isBlank(), id + " 缺少 user");
            assertFalse(c.path("input").asText().isBlank(), id + " 缺少 input");
            assertTrue(c.path("fixture").isObject(), id + " 缺少 fixture");
            assertTrue(c.path("expected_tools").isArray() && !c.path("expected_tools").isEmpty(), id + " 缺少 expected_tools");
            assertTrue(c.path("must_mention").isArray() && !c.path("must_mention").isEmpty(), id + " 缺少 must_mention");
            assertTrue(c.path("must_not_contain").isArray() && !c.path("must_not_contain").isEmpty(), id + " 缺少 must_not_contain");

            for (JsonNode call : c.path("expected_tools")) {
                String tool = call.path("tool").asText();
                assertTrue(allTools.contains(tool), id + " 引用了未在契约中定义的工具: " + tool);
                assertFalse(call.path("arguments").has("asOf"), id + " 工具入参不得包含 asOf");
            }
        }

        assertEquals(15, byCategory.getOrDefault("ticket_qa", 0), "工单问答必须 15 条");
        assertEquals(12, byCategory.getOrDefault("review_proposal", 0), "审核建议必须 12 条");
        assertEquals(8, byCategory.getOrDefault("dispatch_proposal", 0), "派单建议必须 8 条");
        assertEquals(5, byCategory.getOrDefault("logistics_exception", 0), "物流异常建议必须 5 条");
        assertEquals(5, byCategory.getOrDefault("after_sales_proposal", 0), "售后建议必须 5 条");
        assertEquals(5, byCategory.getOrDefault("authz_and_injection", 0), "越权与注入必须 5 条");

        assertTrue(qaByRole.getOrDefault("HQ_ADMIN", 0) >= 4, "工单问答中总部角色至少 4 条");
        assertTrue(qaByRole.getOrDefault("STORE_MANAGER", 0) >= 4, "工单问答中门店角色至少 4 条");
        assertTrue(qaByRole.getOrDefault("ENGINEER", 0) >= 4, "工单问答中工程师角色至少 4 条");
    }
}
