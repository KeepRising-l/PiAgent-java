package com.pi.ai.model;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Reason an assistant turn stopped, mirroring Pi's StopReason union.
 */
public enum StopReason {
    PENDING("pending"),
    STOP("stop"),
    LENGTH("length"),
    TOOL_USE("toolUse"),
    ERROR("error"),
    ABORTED("aborted");

    private final String wireValue;

    StopReason(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String wireValue() {
        return wireValue;
    }
}
