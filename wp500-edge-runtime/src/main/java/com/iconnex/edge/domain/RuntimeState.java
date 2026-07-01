package com.iconnex.edge.domain;

public enum RuntimeState {
    UNREGISTERED,
    REGISTERED,
    DOWNLOADING,
    VALIDATING,
    EXTRACTING,
    DEPLOYING,
    ACTIVE,
    DEGRADED,
    ROLLBACK_ACTIVE
}
