package com.gaofeng.repair.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gaofeng.auth.config.AuthProperties;
import com.gaofeng.auth.config.PemUtils;
import com.gaofeng.repair.access.domain.Role;
import com.gaofeng.repair.agent.config.AgentProperties;
import com.gaofeng.repair.common.RepairException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 签发与校验短时效 Agent 工具令牌（独立用途密钥，绝不复用会话 JWT 签名密钥）。
 */
@Service
public class AgentTokenService {

    public static final String REQUIRED_SCOPE = "agent:tools";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final byte[] signingKey;
    private final int ttlSeconds;

    public record AgentTokenClaims(
            String sessionId,
            long userId,
            Role role,
            String scope,
            Instant expiresAt,
            Instant asOf
    ) {}

    @Autowired
    public AgentTokenService(AuthProperties authProperties, AgentProperties agentProperties) {
        this.ttlSeconds = agentProperties.getTokenTtlSeconds();
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update("repair-agent-tool-token-v1:".getBytes(StandardCharsets.UTF_8));
            if (agentProperties.getSharedSecret() != null && !agentProperties.getSharedSecret().isBlank()) {
                md.update(agentProperties.getSharedSecret().getBytes(StandardCharsets.UTF_8));
            }
            md.update(PemUtils.readPrivateKey(authProperties.getJwt().getPrivateKey()).getEncoded());
            this.signingKey = md.digest();
        } catch (Exception ex) {
            throw new IllegalStateException("Cannot initialize agent token signing key", ex);
        }
    }

    public AgentTokenService(String rawSecret, int ttlSeconds) {
        this.ttlSeconds = ttlSeconds;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update("repair-agent-tool-token-v1:".getBytes(StandardCharsets.UTF_8));
            this.signingKey = md.digest(rawSecret.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            throw new IllegalStateException("Cannot initialize test agent signing key", ex);
        }
    }

    public String issue(String sessionId, long userId, Role role, Instant asOf) {
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(ttlSeconds);
        Map<String, Object> header = Map.of("alg", "HS256", "typ", "AGT");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sid", sessionId);
        payload.put("uid", userId);
        payload.put("role", role.name());
        payload.put("scope", REQUIRED_SCOPE);
        payload.put("iat", now.getEpochSecond());
        payload.put("exp", exp.getEpochSecond());
        if (asOf != null) {
            payload.put("asOf", asOf.toString());
        }
        try {
            String h = b64Url(JSON.writeValueAsBytes(header));
            String p = b64Url(JSON.writeValueAsBytes(payload));
            String sig = b64Url(hmac(h + "." + p));
            return h + "." + p + "." + sig;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to issue agent token", ex);
        }
    }

    public AgentTokenClaims verify(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw RepairException.forbidden();
        }
        String token = rawToken.startsWith("Bearer ") ? rawToken.substring(7).strip() : rawToken.strip();
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            throw RepairException.forbidden();
        }
        try {
            byte[] expected = hmac(parts[0] + "." + parts[1]);
            byte[] actual = Base64.getUrlDecoder().decode(parts[2]);
            if (!MessageDigest.isEqual(expected, actual)) {
                throw RepairException.forbidden();
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> claims = JSON.readValue(Base64.getUrlDecoder().decode(parts[1]), Map.class);
            String scope = String.valueOf(claims.get("scope"));
            if (!REQUIRED_SCOPE.equals(scope)) {
                throw RepairException.forbidden();
            }
            long expEpoch = ((Number) claims.get("exp")).longValue();
            Instant expiresAt = Instant.ofEpochSecond(expEpoch);
            if (!expiresAt.isAfter(Instant.now())) {
                throw RepairException.forbidden();
            }
            String sessionId = String.valueOf(claims.get("sid"));
            long userId = ((Number) claims.get("uid")).longValue();
            Role role = Role.valueOf(String.valueOf(claims.get("role")));
            Instant asOf = claims.get("asOf") == null ? null : Instant.parse(String.valueOf(claims.get("asOf")));
            return new AgentTokenClaims(sessionId, userId, role, scope, expiresAt, asOf);
        } catch (RepairException ex) {
            throw ex;
        } catch (Exception ex) {
            throw RepairException.forbidden();
        }
    }

    private byte[] hmac(String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }

    private static String b64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
