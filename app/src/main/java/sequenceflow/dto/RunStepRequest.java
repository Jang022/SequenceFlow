package sequenceflow.dto;



public record RunStepRequest(String name,
		LaunchType launchType,
		String target,
		Completion completion,
		Long hwnd,
		String windowTitleContains,
	    String monitorExecutable,      // 추가: 감시할 게임 EXE 경로
	    LauncherAction launcherAction,
	    Long completionTimeoutSeconds,
        Boolean requireZeroExitCode,
        Boolean gameLauncher) {

    public RunStepRequest(String name, LaunchType launchType, String target, Completion completion,
            Long hwnd, String windowTitleContains, String monitorExecutable,
            LauncherAction launcherAction, Long completionTimeoutSeconds, Boolean requireZeroExitCode) {
        this(name, launchType, target, completion, hwnd, windowTitleContains, monitorExecutable,
            launcherAction, completionTimeoutSeconds, requireZeroExitCode, null);
    }
	
    public record LauncherAction(
            String executable,
            String automationId,
            String buttonName
        ) {
        public LauncherAction(String executable, String automationId) {
            this(executable, automationId, null);
        }
    }
	
	
	public enum LaunchType {
		NONE,
		PROGRAM,
		FILE,
		URL
	}
	
	public enum Completion {
		STARTED,
		WINDOW_CLOSED,
		PROCESS_EXITED
	}
}

