package sequenceflow.model;

import java.util.List;

public record SequenceStep(
        String name,
        List<String> command
) {
    public SequenceStep {
        command = List.copyOf(command);
    }
}