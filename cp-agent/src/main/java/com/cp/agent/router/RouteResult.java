package com.cp.agent.router;

import com.cp.common.enums.Intent;

public record RouteResult(Intent intent, String role, double confidence, String reason) {
}
