package me.timetablescheduler.global.exception;

import lombok.Getter;

@Getter
public class LlmException extends ApiException {
	public enum ReasonCode {
		REQUIRED_DATE_EXCLUDED,
		AM_PM_REQUIRED,
		SCOPED_WEEKDAY_EXCLUSION_UNSUPPORTED
	}

	private final ReasonCode reasonCode;

	public LlmException(ExceptionCode exceptionCode, String message) {
		super(exceptionCode, message);
		this.reasonCode = null;
	}

	public LlmException(ExceptionCode code) {
		this(code, code.getMessage());
	}

	public LlmException(ReasonCode reasonCode) {
		super(ExceptionCode.LLM_CLARIFICATION_REQUIRED);
		this.reasonCode = reasonCode;
	}
}
