package com.example.statemachine.controller;

import com.example.statemachine.dto.api.GenerateOtpRequest;
import com.example.statemachine.dto.api.OtpResponse;
import com.example.statemachine.dto.api.VerifyOtpRequest;
import com.example.statemachine.service.OtpService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/otp")
@Tag(name = "OTP brain", description = "Generate and verify onboarding OTPs")
public class OtpController {

    private final OtpService otpService;

    public OtpController(OtpService otpService) {
        this.otpService = otpService;
    }

    @Operation(
            operationId = "generateOtp",
            summary = "Generate an OTP",
            description = "Use X-Action=generateotp. The OTP value is never returned.")
    @PostMapping(
            headers = "X-Action=generateotp",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<OtpResponse> generate(@Valid @RequestBody GenerateOtpRequest request) {
        return ResponseEntity.status(201).body(otpService.generate(request));
    }

    @Operation(
            operationId = "verifyOtp",
            summary = "Verify an OTP",
            description = "Use X-Action=verifyotp. Successful verification advances the workflow.")
    @PostMapping(
            headers = "X-Action=verifyotp",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<OtpResponse> verify(@Valid @RequestBody VerifyOtpRequest request) {
        return ResponseEntity.ok(otpService.verify(request));
    }
}
