package com.iconnex.edge.domain;

public enum RuntimeState {
    IDLE,
    UNREGISTERED,
    REGISTERED,
    DOWNLOADING,
    VALIDATING,
    EXTRACTING,
    DEPLOYING,
    DRAINING,
    UNLOADING,
    LOADING,
    WARMUP,
    ACTIVE,
    DEGRADED,
    ROLLBACK_ACTIVE
}
