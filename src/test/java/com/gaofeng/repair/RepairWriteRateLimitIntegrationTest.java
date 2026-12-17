package com.gaofeng.repair;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;

import static com.gaofeng.repair.RepairIdentityIntegrationTest.*;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfSystemProperty(named = "repair.integration", matches = "true")
class RepairWriteRateLimitIntegrationTest {
    private static final String API = "/api/v1/repair";
    private static final int IP_LIMIT = 8;

    @BeforeAll static void prepare() throws Exception {
        prepareWith(Map.of(
                "app.protection.repair-write-ip-per-minute", IP_LIMIT,
                "app.protection.repair-write-account-per-minute", 2,
                // The HTTP client simulates the trusted local Nginx.
                "server.forward-headers-strategy", "native",
                "server.tomcat.remoteip.internal-proxies", "127[.]0[.]0[.]1"));
    }

    @AfterAll static void tearDown() throws Exception {
        cleanup();
    }

    @Test void accountQuotaFollowsMemberAcrossSessionsAndIps() throws Exception {
        String email = "rate-" + database + "@repair.example";
        String ip = testIp();
        var invited = requestFrom("POST", API + "/invitations",
                Map.of("email", email, "role", "ENGINEER", "storeIds", java.util.List.of()), hq, ip);
        assertThat(invited.status()).isEqualTo(201);
        String invitation = invited.body().path("activationPath").asText().split("token=")[1];
        assertThat(requestFrom("POST", API + "/invitations/accept",
                Map.of("token", invitation, "displayName", "测试工程师", "password", PASSWORD), null, ip)
                .status()).isEqualTo(200);
        var created = requestFrom("POST", API + "/stores",
                Map.of("code", "LIMIT-ONE", "name", "测试门店 LIMIT-ONE", "region", "华东",
                        "address", "合成数据地址", "status", "ACTIVE"), hq, ip);
        assertThat(created.status()).isEqualTo(201);
        String storeId = created.body().path("id").asText();
        String secondSession = login("hq@repair.example").body().path("token").path("accessToken").asText();
        assertThat(secondSession).isNotBlank().isNotEqualTo(hq);

        var update = Map.of("code", "LIMIT-ONE", "name", "不应写入", "region", "华东",
                "address", "合成数据地址", "status", "ACTIVE", "expectedVersion", 0);
        var blocked = requestFrom("PUT", API + "/stores/" + storeId, update, secondSession, testIp());
        assertLimited(blocked);
        assertThat(db.queryForObject("SELECT name FROM repair_stores WHERE code='LIMIT-ONE'", String.class))
                .isEqualTo("测试门店 LIMIT-ONE");

        assertThat(request("GET", API + "/session", null, hq, null).status()).isEqualTo(200);
        String otherAccount = login(email).body().path("token").path("accessToken").asText();
        var member = request("GET", API + "/session", null, otherAccount, null);
        var profile = Map.of("expectedVersion", member.body().path("memberVersion").asInt(),
                "displayName", "测试工程师", "contactPhone", "13800000001");
        assertThat(requestFrom("PATCH", API + "/me/profile", profile, otherAccount, ip).status()).isEqualTo(200);
    }

    @Test void ipQuotaCountsUnauthenticatedWritesAcrossMethodsAndResourceIds() throws Exception {
        String ip = testIp();
        for (int i = 1; i <= IP_LIMIT; i++) {
            String path = (i % 2 == 0 ? "/api/v1/%72epair" : API) + "/stores/" + i;
            assertThat(requestFrom("PUT", path, Map.of(), null, ip).status()).isEqualTo(401);
        }
        assertLimited(requestFrom("POST", API + "/tickets", Map.of(), null, ip));
        assertLimited(requestFrom("POST", "/api/v1/%72epair/tickets", Map.of(), null, ip));
        assertThat(requestFrom("GET", API + "/session", null, hq, ip).status()).isEqualTo(200);
        assertThat(requestFrom("POST", API + "/tickets", Map.of(), null, testIp()).status()).isEqualTo(401);
    }

    private static Result requestFrom(String method, String path, Object body, String token, String ip) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", ip)
                .header("X-Repair-CSRF", "1")
                .header("Idempotency-Key", UUID.randomUUID().toString());
        if (token != null) request.header("Authorization", "Bearer " + token);
        var payload = body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
        var response = client.send(request.method(method, payload).build(), HttpResponse.BodyHandlers.ofString());
        return new Result(response.statusCode(), json.readTree(response.body()),
                response.headers().firstValue("X-Request-Id").orElse(""), response.headers());
    }

    private static void assertLimited(Result result) {
        assertThat(result.status()).isEqualTo(429);
        assertThat(result.body().path("code").asText()).isEqualTo("TOO_MANY_REQUESTS");
        assertThat(result.requestId()).isNotBlank().isEqualTo(result.body().path("requestId").asText());
        assertThat(Integer.parseInt(result.headers().firstValue("Retry-After").orElseThrow())).isBetween(1, 60);
    }

    private static String testIp() {
        String[] groups = UUID.randomUUID().toString().split("-");
        return "2001:db8::" + groups[1] + ":" + groups[2] + ":" + groups[3];
    }
}
