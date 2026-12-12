package com.cp.business.rpc;

import org.apache.dubbo.config.spring.context.annotation.EnableDubbo;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration
@EnableDubbo(scanBasePackageClasses = AgentRpcProvider.class)
@Profile({"agent-provider", "distributed"})
class AgentRpcConfiguration {
}
