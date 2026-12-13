package com.lithin.sova.domain;

public enum TriageCategory {
    PENDING_TRIAGE,
    TRANSIENT_UPSTREAM,
    RATE_LIMITED,
    BAD_PAYLOAD,
    CODE_BUG,
    UNKNOWN
}
