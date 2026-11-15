package com.example.statemachine.dto.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record GenerateOtpRequest(
        @NotBlank @Size(max = 100) String referenceId,
        @NotBlank @Pattern(regexp = "[0-9]{10,15}") String mobileNumber) {}
