package sequenceflow.dto;

import java.util.List;

public record SequenceRunRequest(List<RunStepRequest> steps, Integer startStep) {
    public SequenceRunRequest(List<RunStepRequest> steps) {
        this(steps, null);
    }

    public int firstStepNumber() {
        return startStep == null ? 1 : startStep;
    }
}
