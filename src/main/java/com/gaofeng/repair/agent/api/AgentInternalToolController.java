package com.gaofeng.repair.agent.api;

import com.gaofeng.repair.agent.api.dto.AgentDtos.ToolInvokeRequest;
import com.gaofeng.repair.agent.api.dto.AgentDtos.ToolInvokeResponse;
import com.gaofeng.repair.agent.config.AgentProperties;
import com.gaofeng.repair.agent.service.AgentToolGatewayService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * Python → Java 内部只读工具调用网关（独立校验短时效 agent 令牌，不走浏览器用户 JWT）。
 */
@RestController
@RequestMapping("/internal/agent/tools")
@RequiredArgsConstructor
public class AgentInternalToolController {

    private final AgentProperties properties;
    private final AgentToolGatewayService gatewayService;

    @PostMapping("/{tool}")
    public ToolInvokeResponse invoke(
            @PathVariable String tool,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) ToolInvokeRequest request
    ) {
        if (!properties.isEnabled()) {
            return ToolInvokeResponse.failure("FORBIDDEN", AgentToolGatewayService.UNIFIED_DENIED_MESSAGE);
        }
        return gatewayService.invoke(authorization, tool, request);
    }
}
