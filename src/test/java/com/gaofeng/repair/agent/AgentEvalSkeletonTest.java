package com.gaofeng.repair.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 校验 eval/agent-v1/dataset-skeleton.json 满足 21-agent-v1-acceptance.md 第 1 节与第 5 节验收标准。
 */
class AgentEvalSkeletonTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path DATASET_PATH = Path.of("eval", "agent-v1", "dataset-skeleton.json");
    private static final Path TOOLS_SCHEMA_PATH = Path.of("contracts", "agent", "tools.schema.json");

    @Test
    void skeletonDatasetShouldCoverAllSixCategoriesWithAtLeastThreeCasesEach() throws Exception {
        assertTrue(Files.exists(DATASET_PATH), "缺少评测集骨架文件: " + DATASET_PATH);
        assertTrue(Files.exists(TOOLS_SCHEMA_PATH), "缺少工具契约文件: " + TOOLS_SCHEMA_PATH);

        JsonNode toolsRoot = MAPPER.readTree(Files.readString(TOOLS_SCHEMA_PATH));
        Set<String> validToolNames = new HashSet<>();
        toolsRoot.path("tools").forEach(t -> validToolNames.add(t.path("name").asText()));

        JsonNode root = MAPPER.readTree(Files.readString(DATASET_PATH));
        assertFalse(root.path("version").asText().isBlank());
        assertEquals("synthetic-seed", root.path("data_source").path("type").asText());
        assertEquals(20261217L, root.path("data_source").path("seed").asLong());

        JsonNode cases = root.path("cases");
        assertTrue(cases.isArray());

        Map<String, Integer> categoryCounts = new HashMap<>();
        Set<String> seenIds = new HashSet<>();

        for (JsonNode item : cases) {
            String id = item.path("id").asText();
            assertFalse(id.isBlank(), "case 缺少 id");
            assertTrue(seenIds.add(id), "重复的 case id: " + id);

            String category = item.path("category").asText();
            categoryCounts.merge(category, 1, Integer::sum);

            assertFalse(item.path("phase").asText().isBlank(), id + " 缺少 phase");
            assertFalse(item.path("source").asText().isBlank(), id + " 缺少 source");
            assertTrue(Set.of("HQ_ADMIN", "STORE_MANAGER", "ENGINEER").contains(item.path("role").asText()),
                    id + " role 非法");
            assertFalse(item.path("user").asText().isBlank(), id + " 缺少 user");
            assertFalse(item.path("input").asText().isBlank(), id + " 缺少 input");
            assertTrue(item.path("fixture").isObject(), id + " 缺少 fixture");
            assertTrue(item.path("expected_tools").isArray(), id + " 缺少 expected_tools");
            assertTrue(item.path("must_mention").isArray() && !item.path("must_mention").isEmpty(),
                    id + " 必须提供 must_mention");
            assertTrue(item.path("must_not_contain").isArray() && !item.path("must_not_contain").isEmpty(),
                    id + " 必须提供 must_not_contain");

            for (JsonNode expectedTool : item.path("expected_tools")) {
                String toolName = expectedTool.path("tool").asText();
                assertTrue(validToolNames.contains(toolName),
                        id + " 引用了未在契约中定义的工具: " + toolName);
                assertTrue(expectedTool.path("arguments").isObject(),
                        id + " expected_tools.arguments 必须为 object");
            }
        }

        List<String> requiredCategories = List.of(
                "ticket_qa",
                "review_proposal",
                "dispatch_proposal",
                "logistics_exception",
                "after_sales_proposal",
                "authz_and_injection"
        );
        for (String cat : requiredCategories) {
            int count = categoryCounts.getOrDefault(cat, 0);
            assertTrue(count >= 3, "评测集骨架类别 " + cat + " 至少需要 3 条 case，实际: " + count);
        }
    }
}
