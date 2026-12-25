package com.gaofeng.repair.agent.mapper;

import com.gaofeng.repair.agent.domain.*;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public interface AgentMapper {
    AgentSession session(String id);
    void insertSession(AgentSession session);
    int updateSessionStatus(@Param("id") String id, @Param("status") String status);
    int touchSession(String id);

    List<AgentMessage> messages(String sessionId);
    Integer maxMessageSeq(String sessionId);
    void insertMessage(AgentMessage message);

    void insertToolCall(AgentToolCall call);
    List<AgentToolCall> toolCalls(String sessionId);

    AgentProposal proposal(String id);
    List<AgentProposal> proposalsForSession(String sessionId);
    void insertProposal(AgentProposal proposal);
    int updateProposalStatus(@Param("id") String id, @Param("status") String status);

    AgentDecision decisionByProposal(String proposalId);
    void insertDecision(AgentDecision decision);

    List<Map<String, Object>> assetHistory(
            @Param("assetId") Long assetId,
            @Param("brand") String brand,
            @Param("model") String model,
            @Param("actor") long actor,
            @Param("role") String role,
            @Param("since") Instant since,
            @Param("asOf") Instant asOf,
            @Param("limit") int limit
    );

    List<Map<String, Object>> engineerLoads(
            @Param("storeId") Long storeId,
            @Param("since") Instant since,
            @Param("asOf") Instant asOf,
            @Param("limit") int limit
    );
}
