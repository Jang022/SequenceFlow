package sequenceflow.service;

/**
 * 프로그램 실행 결과
 * Process가 null이면 실행한 프로세스를 직접 추적할 수 없다는 의미
 */
public record LaunchResult(Process process, ProcessHandle shellProcess) {
    public LaunchResult(Process process) {
        this(process, null);
    }

    public ProcessHandle handle() {
        return process == null ? shellProcess : process.toHandle();
    }

    public Long pid() {
        ProcessHandle handle = handle();
        return handle == null ? null : handle.pid();
    }
}
