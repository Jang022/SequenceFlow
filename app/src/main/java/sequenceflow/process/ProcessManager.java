package sequenceflow.process;

import sequenceflow.model.SequenceStep;

import java.io.IOException;

public class ProcessManager {

    public void execute(SequenceStep step)
            throws IOException, InterruptedException {

        System.out.println("[실행] " + step.name());

        ProcessBuilder builder =
                new ProcessBuilder(step.command());

        Process process = builder.start();

        // 실행한 프로세스가 종료될 때까지 대기
        int exitCode = process.waitFor();

        System.out.println(
            "[종료] " + step.name()
            + " / 종료 코드: " + exitCode
        );

        if (exitCode != 0) {
            throw new IOException(
                step.name() + " 실행 실패 또는 비정상 종료"
            );
        }
    }
}