package com.example.statemachine.service;

import com.example.statemachine.dto.api.GenerateOtpRequest;
import com.example.statemachine.dto.api.OtpResponse;
import com.example.statemachine.dto.api.RequestMetadata;
import com.example.statemachine.dto.api.VerifyOtpRequest;
import com.example.statemachine.dto.api.WorkflowDetails;
import com.example.statemachine.exception.WorkflowFailure;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class OtpService {

    private static final Logger LOG = LoggerFactory.getLogger(OtpService.class);
    private static final String LOCAL_OTP = "123456";

    private final WorkflowExecutionService workflowExecutionService;
    private final Map<String, String> otpByReferenceId = new ConcurrentHashMap<>();

    public OtpService(WorkflowExecutionService workflowExecutionService) {
        this.workflowExecutionService = workflowExecutionService;
    }

    public OtpResponse generate(GenerateOtpRequest request) {
        ensureWorkflowExists(request.referenceId());

        otpByReferenceId.put(request.referenceId(), LOCAL_OTP);
        LOG.info("OTP generated. referenceId={}", request.referenceId());
        return new OtpResponse("generateotp", request.referenceId(), "GENERATED", null, "OTP generated successfully.");
    }

    public OtpResponse verify(VerifyOtpRequest request) {
        String generatedOtp = otpByReferenceId.remove(request.referenceId());
        if (generatedOtp == null) {
            throw WorkflowFailure.invalid("No OTP has been generated for this referenceId.");
        }
        if (!generatedOtp.equals(request.otp())) {
            throw WorkflowFailure.invalid("The OTP is invalid.");
        }

        WorkflowDetails workflow = submitOtpVerifiedEvent(request.referenceId());
        LOG.info("OTP verified. referenceId={}, workflowState={}", request.referenceId(), workflow.currentState());
        return new OtpResponse(
                "verifyotp", request.referenceId(), "VERIFIED", workflow.currentState(), "OTP verified successfully.");
    }

    private WorkflowDetails submitOtpVerifiedEvent(String referenceId) {
        try {
            return workflowExecutionService.submitEvent(new RequestMetadata(
                    "SUBMIT_EVENT",
                    UUID.randomUUID().toString(),
                    referenceId,
                    "OTP_VERIFIED",
                    "otp-verified-" + UUID.randomUUID(),
                    null));
        } catch (Exception exception) {
            throw new IllegalStateException("Could not update the workflow after OTP verification.", exception);
        }
    }

    private void ensureWorkflowExists(String referenceId) {
        try {
            workflowExecutionService.getWorkflowState(referenceId);
        } catch (WorkflowFailure failure) {
            throw failure;
        } catch (Exception exception) {
            throw new IllegalStateException("Could not load the workflow before generating an OTP.", exception);
        }
    }
}
