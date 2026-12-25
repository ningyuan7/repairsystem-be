package com.gaofeng.repair.agent;

import com.gaofeng.repair.access.domain.Role;
import com.gaofeng.repair.agent.service.AgentTokenService;
import com.gaofeng.repair.agent.service.AgentTokenService.AgentTokenClaims;
import com.gaofeng.repair.common.RepairException;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证短时效 Agent 令牌的签发、校验、过期、scope 与 asOf 绑定。
 */
class AgentTokenServiceTest {

    private final AgentTokenService service = new AgentTokenService("unit-test-agent-signing-secret-v1", 300);

    @Test
    void issueAndVerifyShouldPreserveBindingsAndOptionalAsOf() {
        Instant asOf = Instant.parse("2026-12-10T06:00:00Z");
        String token = service.issue("sess-001", 42L, Role.STORE_MANAGER, asOf);

        AgentTokenClaims claims = service.verify(token);
        assertEquals("sess-001", claims.sessionId());
        assertEquals(42L, claims.userId());
        assertEquals(Role.STORE_MANAGER, claims.role());
        assertEquals("agent:tools", claims.scope());
        assertEquals(asOf, claims.asOf());
        assertTrue(claims.expiresAt().isAfter(Instant.now()));
    }

    @Test
    void tamperedSignatureShouldBeRejected() {
        String token = service.issue("sess-002", 7L, Role.HQ_ADMIN, null);
        String tampered = token.substring(0, token.length() - 2) + (token.endsWith("aa") ? "bb" : "aa");
        RepairException ex = assertThrows(RepairException.class, () -> service.verify(tampered));
        assertEquals("FORBIDDEN", ex.getCode());
    }

    @Test
    void expiredTokenShouldBeRejected() {
        AgentTokenService expiredService = new AgentTokenService("unit-test-agent-signing-secret-v1", -5);
        String token = expiredService.issue("sess-003", 7L, Role.ENGINEER, null);
        RepairException ex = assertThrows(RepairException.class, () -> service.verify(token));
        assertEquals("FORBIDDEN", ex.getCode());
    }

    @Test
    void differentSigningSecretShouldRejectToken() {
        AgentTokenService other = new AgentTokenService("different-secret-key", 300);
        String token = service.issue("sess-004", 9L, Role.HQ_ADMIN, null);
        assertThrows(RepairException.class, () -> other.verify(token));
    }
}
