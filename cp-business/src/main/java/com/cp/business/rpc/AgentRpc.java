package com.cp.business.rpc;

/** 内部 RPC 契约，传输 JSON，避免绑定 Dubbo 的业务对象序列化。 */
public interface AgentRpc {
    String invoke(String request);
}
