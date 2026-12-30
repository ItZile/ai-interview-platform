package com.example.guard;

public class AiGuardException extends RuntimeException {
    private final AiErrorCode errorCode;
    private final String stage;

    public AiGuardException(AiErrorCode errorCode, String stage, String message) {
        super(message);
        this.errorCode = errorCode;
        this.stage = stage;
    }

    public AiErrorCode getErrorCode() {
        return errorCode;
    }

    public String getStage() {
        return stage;
    }
}
