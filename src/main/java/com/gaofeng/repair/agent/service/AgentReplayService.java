package com.gaofeng.repair.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.gaofeng.repair.access.domain.Role;
import com.gaofeng.repair.agent.service.AgentTokenService.AgentTokenClaims;
import com.gaofeng.repair.agent.service.AsOfStateReconstructor.ReconstructedTicketState;
import com.gaofeng.repair.ticket.domain.Ticket;
import com.gaofeng.repair.ticket.domain.TicketEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 第 8 步（C2）历史回放引擎：
 * - 过去 90 天按品类/门店分层抽样；
 * - 还原审核前一刻（asOf）状态并签发带 asOf 的短时效令牌；
 * - 对比 Agent 建议与规则对照策略，计算一致率、三类归因与 10 条人工抽检清单；
 * - 仅将报告落盘至 target/，绝不写回业务库。
 */
@Service
@RequiredArgsConstructor
public class AgentReplayService {

    public static final int DEFAULT_WINDOW_DAYS = 90;
    public static final int MANUAL_AUDIT_SIZE = 10;

    private final AsOfStateReconstructor reconstructor;
    private final AgentTokenService tokenService;
    private final ObjectMapper objectMapper;

    public enum DisagreementAttribution {
        AGENT_BETTER,
        BASELINE_DIFFERENCE,
        INSUFFICIENT_INFO
    }

    public record ReplaySampleInput(
            Ticket ticket,
            List<TicketEvent> events,
            String baselinePlan,
            String agentPlan,
            int historySampleSize
    ) {}

    public record ReplayCaseResult(
            Long ticketId,
            String ticketNo,
            String categoryName,
            Instant asOf,
            boolean asOfTokenVerified,
            String reconstructedStatus,
            String baselinePlan,
            String agentPlan,
            boolean agreed,
            String attribution,
            int historySampleSize
    ) {}

    public record ReplayReport(
            Instant generatedAt,
            int windowDays,
            String baselineType,
            int sampledCount,
            int agreedCount,
            int disagreedCount,
            double agreementRate,
            Map<String, Integer> disagreementAttribution,
            List<ReplayCaseResult> manualAuditList,
            List<ReplayCaseResult> cases
    ) {}

    public ReplayReport runReplay(
            List<ReplaySampleInput> candidates,
            Instant now,
            int maxSamples,
            long actorUserId,
            Role actorRole,
            Path outputPath
    ) throws IOException {
        Instant refNow = now == null ? Instant.now() : now;
        Instant cutoff = refNow.minus(DEFAULT_WINDOW_DAYS, ChronoUnit.DAYS);

        List<ReplaySampleInput> inWindow = (candidates == null ? List.<ReplaySampleInput>of() : candidates).stream()
                .filter(c -> c.ticket() != null && c.ticket().getSubmittedAt() != null
                        && !c.ticket().getSubmittedAt().isBefore(cutoff)
                        && !c.ticket().getSubmittedAt().isAfter(refNow))
                .toList();

        List<ReplaySampleInput> sampled = stratifiedSample(inWindow, Math.max(1, maxSamples));

        List<ReplayCaseResult> results = new ArrayList<>(sampled.size());
        Map<String, Integer> attributionCounts = new LinkedHashMap<>();
        attributionCounts.put(DisagreementAttribution.AGENT_BETTER.name(), 0);
        attributionCounts.put(DisagreementAttribution.BASELINE_DIFFERENCE.name(), 0);
        attributionCounts.put(DisagreementAttribution.INSUFFICIENT_INFO.name(), 0);

        int agreedCount = 0;
        for (ReplaySampleInput item : sampled) {
            Instant asOf = reconstructor.resolvePreReviewAsOf(item.events(), item.ticket().getSubmittedAt());
            ReconstructedTicketState snap = reconstructor.reconstruct(item.ticket(), item.events(), asOf);

            // 签发并验签带 asOf 的短时效令牌，确保工具层强制按 asOf 过滤
            String token = tokenService.issue("replay-" + item.ticket().getId(), actorUserId, actorRole, asOf);
            AgentTokenClaims verified = tokenService.verify(token);
            boolean tokenOk = asOf.equals(verified.asOf());

            boolean agreed = Objects.equals(item.baselinePlan(), item.agentPlan());
            String attribution = null;
            if (agreed) {
                agreedCount++;
            } else {
                DisagreementAttribution attr = classifyDisagreement(item);
                attribution = attr.name();
                attributionCounts.merge(attribution, 1, Integer::sum);
            }

            results.add(new ReplayCaseResult(
                    item.ticket().getId(),
                    item.ticket().getTicketNo(),
                    snap.categoryName(),
                    asOf,
                    tokenOk,
                    snap.reconstructedStatus(),
                    item.baselinePlan(),
                    item.agentPlan(),
                    agreed,
                    attribution,
                    item.historySampleSize()
            ));
        }

        int total = results.size();
        int disagreedCount = total - agreedCount;
        double rate = total == 0 ? 0.0 : (double) agreedCount / total;
        List<ReplayCaseResult> manualAudit = selectManualAuditList(results, MANUAL_AUDIT_SIZE);

        ReplayReport report = new ReplayReport(
                refNow,
                DEFAULT_WINDOW_DAYS,
                "synthetic-seed-rule-baseline",
                total,
                agreedCount,
                disagreedCount,
                Math.round(rate * 10000.0) / 10000.0,
                attributionCounts,
                manualAudit,
                results
        );

        if (outputPath != null) {
            Path parent = outputPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            ObjectMapper writer = objectMapper.copy()
                    .registerModule(new JavaTimeModule())
                    .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                    .enable(SerializationFeature.INDENT_OUTPUT);
            Files.writeString(outputPath, writer.writeValueAsString(report));
        }
        return report;
    }

    /**
     * 按品类轮转分层抽样，保证不同设备品类在回放集中均匀覆盖。
     */
    private List<ReplaySampleInput> stratifiedSample(List<ReplaySampleInput> pool, int maxSamples) {
        if (pool.size() <= maxSamples) {
            return pool;
        }
        Map<String, Deque<ReplaySampleInput>> strata = new LinkedHashMap<>();
        for (ReplaySampleInput item : pool) {
            String cat = item.ticket().getCategoryName() == null ? "其他" : item.ticket().getCategoryName();
            strata.computeIfAbsent(cat, k -> new ArrayDeque<>()).addLast(item);
        }
        List<ReplaySampleInput> selected = new ArrayList<>(maxSamples);
        while (selected.size() < maxSamples) {
            boolean progressed = false;
            for (Deque<ReplaySampleInput> q : strata.values()) {
                if (!q.isEmpty() && selected.size() < maxSamples) {
                    selected.add(q.removeFirst());
                    progressed = true;
                }
            }
            if (!progressed) {
                break;
            }
        }
        return selected;
    }

    /**
     * 不一致 case 三类归因规则：
     * - 历史样本量 < 3 或描述信息不明 -> INSUFFICIENT_INFO（当时信息不足）
     * - 高样本量（>= 10）且 Agent 给出整机替换 -> AGENT_BETTER（Agent 结合历史频次判断更合理）
     * - 其余 -> BASELINE_DIFFERENCE（原规则策略更保守或激进）
     */
    private DisagreementAttribution classifyDisagreement(ReplaySampleInput item) {
        String desc = item.ticket().getDescription() == null ? "" : item.ticket().getDescription();
        if (item.historySampleSize() < 3 || desc.contains("原因不明") || desc.length() < 8) {
            return DisagreementAttribution.INSUFFICIENT_INFO;
        }
        if (item.historySampleSize() >= 10 && "REPLACEMENT".equals(item.agentPlan())) {
            return DisagreementAttribution.AGENT_BETTER;
        }
        return DisagreementAttribution.BASELINE_DIFFERENCE;
    }

    private List<ReplayCaseResult> selectManualAuditList(List<ReplayCaseResult> results, int targetSize) {
        List<ReplayCaseResult> audit = new ArrayList<>(targetSize);
        for (ReplayCaseResult r : results) {
            if (!r.agreed() && audit.size() < targetSize) {
                audit.add(r);
            }
        }
        for (ReplayCaseResult r : results) {
            if (r.agreed() && audit.size() < targetSize) {
                audit.add(r);
            }
        }
        return audit;
    }
}
