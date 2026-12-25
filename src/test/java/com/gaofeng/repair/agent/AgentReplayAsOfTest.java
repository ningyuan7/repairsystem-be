package com.gaofeng.repair.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.repair.access.domain.Role;
import com.gaofeng.repair.agent.service.AgentReplayService;
import com.gaofeng.repair.agent.service.AgentReplayService.*;
import com.gaofeng.repair.agent.service.AgentTokenService;
import com.gaofeng.repair.agent.service.AsOfStateReconstructor;
import com.gaofeng.repair.agent.service.AsOfStateReconstructor.ReconstructedTicketState;
import com.gaofeng.repair.ticket.domain.Ticket;
import com.gaofeng.repair.ticket.domain.TicketEvent;
import com.gaofeng.repair.ticket.domain.TicketStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第 8 步（C2）历史回放 as-of 重建与报告生成测试：
 * 1. 基于时间线事件重建历史状态，不泄露 asOf 之后的未来状态与原地更新字段。
 * 2. 90 天分层抽样、带 asOf 令牌签发、规则对照策略一致率、三类归因与 10 条人工抽检清单。
 * 3. 报告只写文件（target/），不写回业务库。
 */
class AgentReplayAsOfTest {

    private final AsOfStateReconstructor reconstructor = new AsOfStateReconstructor();
    private final AgentTokenService tokenService = new AgentTokenService("replay-test-secret", 300);
    private final AgentReplayService replayService = new AgentReplayService(reconstructor, tokenService, new ObjectMapper());

    @Test
    void reconstructShouldRestorePreReviewSnapshotAndExcludeFutureInPlaceFields() {
        Instant t0 = Instant.parse("2026-10-10T08:00:00Z"); // 提交
        Instant t1 = Instant.parse("2026-10-10T10:00:00Z"); // 审核通过
        Instant t2 = Instant.parse("2026-10-12T15:00:00Z"); // 验收完成

        // 当前数据库中的工单已是终态 COMPLETED，包含未来信息
        Ticket current = new Ticket();
        current.setId(701L);
        current.setTicketNo("WX701");
        current.setStoreId(1L);
        current.setCategoryName("冷柜");
        current.setDescription("冷柜门封条老化漏冷");
        current.setStatus(TicketStatus.COMPLETED);
        current.setResolutionPlan("PART_REPAIR");
        current.setProcurementRequired(true);
        current.setSubmittedAt(t0);
        current.setCompletedAt(t2);
        current.setVersion(9);

        TicketEvent eSubmit = ev(1L, 701L, "submit", null, "SUBMITTED", t0);
        TicketEvent eApprove = ev(2L, 701L, "approve", "SUBMITTED", "WAITING_PROCUREMENT", t1);
        TicketEvent eConfirm = ev(3L, 701L, "confirm", "WAITING_ACCEPTANCE", "COMPLETED", t2);

        // 回放到审核前一刻（t1 - 1ms）
        Instant asOf = reconstructor.resolvePreReviewAsOf(List.of(eSubmit, eApprove, eConfirm), t0);
        assertEquals(t1.minusMillis(1), asOf);

        ReconstructedTicketState snap = reconstructor.reconstruct(current, List.of(eSubmit, eApprove, eConfirm), asOf);
        assertEquals("SUBMITTED", snap.reconstructedStatus(), "审核前一刻状态必须还原为 SUBMITTED");
        assertEquals(1, snap.visibleEventsCount(), "审核及之后的事件不得泄露");
        assertNull(snap.reconstructedCompletedAt(), "未来完工时间不得泄露");
        assertTrue(snap.excludedInPlaceFields().contains("version"));
        assertTrue(snap.excludedInPlaceFields().contains("resolutionPlan"));
        assertTrue(snap.excludedInPlaceFields().contains("completedAt"));
    }

    @Test
    void replayShouldGenerateReportWithAgreementRateThreeAttributionsAndTenAuditSamples(@TempDir Path tempDir) throws Exception {
        Instant now = Instant.parse("2026-12-20T08:00:00Z");
        List<ReplaySampleInput> inputs = new ArrayList<>();
        String[] categories = {"冷柜", "空调", "收银设备", "照明"};

        for (int i = 1; i <= 16; i++) {
            Instant submitted = now.minus(i * 4L, ChronoUnit.DAYS);
            Instant approved = submitted.plus(2, ChronoUnit.HOURS);
            Ticket t = new Ticket();
            t.setId(800L + i);
            t.setTicketNo("WX" + (800 + i));
            t.setStoreId((long) ((i % 4) + 1));
            t.setCategoryName(categories[i % categories.length]);
            t.setStatus(TicketStatus.COMPLETED);
            t.setSubmittedAt(submitted);

            String baselinePlan;
            String agentPlan;
            int historySamples;
            if (i <= 10) {
                t.setDescription("冷柜门封条老化需要更换");
                baselinePlan = "PART_REPAIR";
                agentPlan = "PART_REPAIR";
                historySamples = 5;
            } else if (i <= 12) {
                t.setDescription("压缩机连续故障且使用超 5 年");
                baselinePlan = "PART_REPAIR";
                agentPlan = "REPLACEMENT";
                historySamples = 12;
            } else if (i <= 14) {
                t.setDescription("排水管轻微堵塞可现场疏通");
                baselinePlan = "PART_REPAIR";
                agentPlan = "REPAIR";
                historySamples = 6;
            } else {
                t.setDescription("设备异常，原因不明");
                baselinePlan = "PART_REPAIR";
                agentPlan = "REPAIR";
                historySamples = 1;
            }

            List<TicketEvent> events = List.of(
                    ev(i * 10L + 1, t.getId(), "submit", null, "SUBMITTED", submitted),
                    ev(i * 10L + 2, t.getId(), "approve", "SUBMITTED", "WAITING_PROCUREMENT", approved)
            );
            inputs.add(new ReplaySampleInput(t, events, baselinePlan, agentPlan, historySamples));
        }

        // 添加一条超过 90 天的旧工单，验证会被 90 天窗口过滤
        Ticket oldTicket = new Ticket();
        oldTicket.setId(999L);
        oldTicket.setTicketNo("WX999");
        oldTicket.setStoreId(1L);
        oldTicket.setCategoryName("冷柜");
        oldTicket.setSubmittedAt(now.minus(120, ChronoUnit.DAYS));
        inputs.add(new ReplaySampleInput(oldTicket, List.of(), "REPAIR", "REPAIR", 3));

        Path reportJson = tempDir.resolve("agent-replay-report.json");
        ReplayReport report = replayService.runReplay(inputs, now, 16, 1L, Role.HQ_ADMIN, reportJson);

        assertEquals("synthetic-seed-rule-baseline", report.baselineType());
        assertEquals(16, report.sampledCount(), "超过 90 天的旧工单应被排除");
        assertEquals(10, report.agreedCount());
        assertEquals(6, report.disagreedCount());
        assertEquals(0.625, report.agreementRate(), 1e-4);

        // 三类归因统计齐全
        assertEquals(2, report.disagreementAttribution().get(DisagreementAttribution.AGENT_BETTER.name()));
        assertEquals(2, report.disagreementAttribution().get(DisagreementAttribution.BASELINE_DIFFERENCE.name()));
        assertEquals(2, report.disagreementAttribution().get(DisagreementAttribution.INSUFFICIENT_INFO.name()));

        // 人工抽检清单恰好 10 条，且全部不一致 case 优先入选
        assertEquals(10, report.manualAuditList().size());
        long disagreedInAudit = report.manualAuditList().stream().filter(i -> !i.agreed()).count();
        assertEquals(6, disagreedInAudit);

        // 验证每条回放记录都签发了合法的 asOf 令牌且无未来泄露
        for (ReplayCaseResult c : report.cases()) {
            assertNotNull(c.asOf());
            assertTrue(c.asOfTokenVerified());
            assertEquals("SUBMITTED", c.reconstructedStatus());
        }

        // 验证 JSON 报告已落盘
        assertTrue(Files.exists(reportJson));
        JsonNode parsed = new ObjectMapper().readTree(Files.readString(reportJson));
        assertEquals(16, parsed.path("sampledCount").asInt());
        assertEquals(10, parsed.path("manualAuditList").size());
    }

    private TicketEvent ev(long id, long ticketId, String action, String from, String to, Instant at) {
        TicketEvent e = new TicketEvent();
        e.setId(id);
        e.setTicketId(ticketId);
        e.setAction(action);
        e.setFromStatus(from);
        e.setToStatus(to);
        e.setCreatedAt(at);
        return e;
    }
}
