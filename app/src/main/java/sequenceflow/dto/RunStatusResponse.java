package sequenceflow.dto;

import java.util.UUID;

public record RunStatusResponse(UUID runId,
		String state,
		int stepNumber,
		int totalSteps,
		String stepName,
		Long hwnd,
		Integer pid,
		String message) {

}
