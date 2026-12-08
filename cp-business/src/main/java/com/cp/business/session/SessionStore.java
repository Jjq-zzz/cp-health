package com.cp.business.session;

import java.util.function.UnaryOperator;

public interface SessionStore {
    Session get(String sessionId);
    Session create();
    /** 采纳客户端提供的会话编号创建会话；若该编号已存在则返回既有会话。 */
    Session create(String sessionId);
    void save(Session session);
    boolean update(String id, UnaryOperator<Session> change);
    int count();
}
