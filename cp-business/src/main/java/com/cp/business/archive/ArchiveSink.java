package com.cp.business.archive;

import com.cp.business.session.Session;
import com.cp.common.envelope.AgentEnvelope;
import com.cp.common.enums.Intent;

@FunctionalInterface
public interface ArchiveSink {
    void capture(Session previous, Session current, Intent intent, AgentEnvelope envelope, String input);
}
