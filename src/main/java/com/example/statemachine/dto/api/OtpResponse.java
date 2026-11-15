package com.example.statemachine.dto.api;

/** Safe response returned by the OTP endpoint. It never contains the OTP value. */
public record OtpResponse(String action, String referenceId, String status, String workflowState, String message) {}
