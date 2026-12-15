package sequenceflow.model;

import java.util.List;

public record Sequence(
        String name,
        List<SequenceStep> steps
) {
    public Sequence {
        steps = List.copyOf(steps);
    }
}