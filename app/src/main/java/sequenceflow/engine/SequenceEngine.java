package sequenceflow.engine;

import sequenceflow.model.Sequence;
import sequenceflow.model.SequenceStep;
import sequenceflow.process.ProcessManager;

public class SequenceEngine {

    private final ProcessManager processManager;

    public SequenceEngine(ProcessManager processManager) {
        this.processManager = processManager;
    }

    public void run(Sequence sequence)
            throws Exception {

        System.out.println(
            "===== 시퀀스 시작: "
            + sequence.name() + " ====="
        );

        for (SequenceStep step : sequence.steps()) {

            processManager.execute(step);

        }

        System.out.println(
            "===== 시퀀스 완료 ====="
        );
    }
}