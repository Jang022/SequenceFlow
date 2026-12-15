
package sequenceflow.service;

import java.nio.file.Path;
import java.nio.file.InvalidPathException;
import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import java.util.Deque;
import java.util.ArrayDeque;
import java.util.HashSet;

import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import sequenceflow.TargetLauncher.TargetLauncher;
import sequenceflow.dto.RunStatusResponse;
import sequenceflow.dto.RunStepRequest;
import sequenceflow.dto.SequenceRunRequest;
import sequenceflow.window.Window;
import sequenceflow.window.WindowManager;

@Service
public class SequenceService {

    private final MonitorService monitorService;

    private final WindowManager windowManager =
        new WindowManager();

    private final TargetLauncher launcher =
        new TargetLauncher();

    //시퀀스 제한 시간 설정
    private static final long DEFAULT_COMPLETION_TIMEOUT_SECONDS = 3600;
    private UUID activeRunId;
    private Thread runner;

    // 실행 ID별 상태 저장
    private final Map<UUID, RunStatusResponse> runs =
        new ConcurrentHashMap<>();
    
    //시퀀스 실행 완료 기록용 큐
    private final Deque<UUID> completedRuns = new ArrayDeque<>();

    private final RunHistory history = new RunHistory(Path.of(
        System.getProperty("user.home"), ".sequenceflow", "run-history.json"
    ));
    
    // HTTP 요청 처리 스레드와 분리
    private final ExecutorService executor =
        Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(
                task, "SequenceRunner"
            );
            thread.setDaemon(true);
            return thread;
        });

    public SequenceService(MonitorService monitorService) {
        this.monitorService = monitorService;
        for (RunStatusResponse record : history.load()) {
            runs.put(record.runId(), record);
            completedRuns.addLast(record.runId());
        }
    }

    public synchronized RunStatusResponse start(SequenceRunRequest request) {

        validate(request);

        if (activeRunId != null) {
            throw new ResponseStatusException(
                HttpStatus.CONFLICT,
                "이미 실행 중인 시퀀스가 있습니다."
            );
        }

        UUID runId = UUID.randomUUID();

        RunStatusResponse initial = new RunStatusResponse(
            runId, "QUEUED", 0,
            request.steps().size(),
            null, null, null,
            "실행 대기"
        );
        activeRunId = runId;
        runs.put(runId, initial);

        try {
            executor.execute(() -> execute(runId, request));
        } catch (RuntimeException e) {
        	activeRunId = null;
            runs.remove(runId);
            throw e;
        }

        return initial;
    }

    public RunStatusResponse getStatus(UUID runId) {

        RunStatusResponse status = runs.get(runId);

        if (status == null) {
            throw new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "존재하지 않는 실행 ID입니다."
            );
        }

        return status;
    }

    // 시퀀스 실행
    private void execute(
            UUID runId,
            SequenceRunRequest request) {
    	
    	synchronized (this) {
    	    runner = Thread.currentThread();
    	}
    	
        List<RunStepRequest> steps = request.steps();
        int currentIndex = 0;
        RunStatusResponse terminal = null;

        try {
            for (int i = request.firstStepNumber() - 1; i < steps.size(); i++) {
            	checkCancellation(runId);
                currentIndex = i + 1;
                RunStepRequest step = steps.get(i);
                long timeoutSeconds = step.completionTimeoutSeconds() == null
                	    ? DEFAULT_COMPLETION_TIMEOUT_SECONDS
                	    : step.completionTimeoutSeconds();
                
                update(
                    runId, "RUNNING", currentIndex,
                    step.name(), null, null,
                    "단계 실행 중"
                );

                // 창 종료 감시가 필요한 경우만
                // 실행 이전의 창 목록 저장
                Set<Long> before = Set.of();

                if (step.completion()
                        == RunStepRequest.Completion.WINDOW_CLOSED
                        && step.launchType()
                        != RunStepRequest.LaunchType.NONE) {

                    before = windowManager.getOpenWindows()
                        .stream()
                        .map(Window::hwnd)
                        .collect(Collectors.toSet());
                }

                // 실행 결과 저장
                RunStepRequest.LauncherAction action = step.launcherAction();
                String monitorExecutable = step.monitorExecutable();
                boolean automatic = Boolean.TRUE.equals(step.gameLauncher()) && action == null;
                boolean shellWindow = step.completion() == RunStepRequest.Completion.WINDOW_CLOSED
                    && (step.launchType() == RunStepRequest.LaunchType.FILE || step.launchType() == RunStepRequest.LaunchType.URL);
                TargetLauncher.GameLauncherHint launcherHint = automatic || (shellWindow && monitorExecutable == null)
                    ? launcher.inspectGameLauncher(step.launchType(), step.target())
                    : null;
                boolean autoClick = automatic && !launcherHint.directGame();
                if (autoClick && isBlank(launcherHint.executable())) {
                    throw new IllegalStateException("등록한 파일이나 주소에 연결된 런처 EXE를 찾지 못했습니다.");
                }
                if (launcherHint != null && launcherHint.directGame() && monitorExecutable == null
                        && step.completion() != RunStepRequest.Completion.STARTED) {
                    throw new IllegalStateException("Steam 게임의 창을 기다리려면 다른 감시 대상에 게임 EXE를 지정하세요. 실행 요청 뒤 진행하려면 '실행 직후'를 선택하세요.");
                }

                Set<ProcessHandle> beforeProcesses = monitorExecutable == null && (launcherHint == null || isBlank(launcherHint.executable()))
                    ? Set.of()
                    : ProcessHandle.allProcesses().collect(Collectors.toSet());
                
                checkCancellation(runId);
                Instant launchTime = Instant.now();
                LaunchResult launchResult = launch(step, autoClick);
                Process launched = launchResult.process();
                ProcessHandle launcherProcess = null;
                Instant gameLaunchTime = null;

                if (action != null) {
                    launcherProcess = awaitExecutable(
                        launcherExecutable(step), Set.of(), 30
                    );
                    checkCancellation(runId);
                    launcher.invokeStartButton(launcherProcess, action.automationId(), action.buttonName());
                } else if (autoClick) {
                    update(runId, "RUNNING", currentIndex, step.name(), null, null, "등록한 런처 창 찾는 중");
                    launcherProcess = awaitGameLauncher(launcherHint.executable(), beforeProcesses, launchResult.handle());
                    checkCancellation(runId);
                    boolean elevated = launcher.requiresElevatedAutomation(launcherProcess);
                    update(runId, "RUNNING", currentIndex, step.name(), null, toStatusPid(launcherProcess.pid()),
                        elevated ? "게임 시작 자동화에 필요한 Windows 관리자 권한 승인 대기" : "런처에서 게임 시작 버튼 찾는 중");
                    before = new HashSet<>(before);
                    for (Window open : windowManager.getOpenWindows()) {
                        before.add(open.hwnd());
                    }
                    gameLaunchTime = Instant.ofEpochMilli(System.currentTimeMillis());
                    launcher.invokeGameStart(launcherProcess, elevated);
                }

                ProcessHandle monitored = monitorExecutable == null
                    ? null
                    : awaitExecutable(monitorExecutable, beforeProcesses, 60);

                if (monitored == null && launcherProcess != null
                        && (launched == null || launcherProcess.pid() != launched.pid())) {
                    monitored = launcherProcess;
                }

                switch (step.completion()) {
                    case STARTED -> {
                        Integer pid = monitored == null
                            ? toStatusPid(launchResult.pid())
                            : toStatusPid(monitored.pid());

                        update(runId, "STEP_COMPLETED", currentIndex, step.name(),
                            null, pid, monitorExecutable != null ? "감시 대상 실행 확인"
                                : launcherProcess != null ? "런처 시작 버튼 실행 완료"
                                : launcherHint != null && launcherHint.directGame() ? "게임 실행 요청 완료" : "실행 요청 완료");
                    }

                    case PROCESS_EXITED -> {
                        boolean requireZero = Boolean.TRUE.equals(step.requireZeroExitCode());

                        boolean waitForGame = autoClick && monitorExecutable == null;
                        Window window = waitForGame
                            ? resolveWindow(step, before, launcherProcess, gameLaunchTime, true, null)
                            : monitored == null && launched == null
                            ? resolveWindow(step, before, null, null, false, null)
                            : null;

                        Long hwnd = window == null ? null : window.hwnd();
                        Integer pid = window == null
                            ? toStatusPid(monitored != null ? monitored.pid() : launched.pid())
                            : Integer.valueOf(window.pid());

                        update(runId, "WATCHING", currentIndex, step.name(),
                            hwnd, pid, "프로세스 종료 대기");

                        Integer exitCode = null;

                        if (window == null && monitored == null && launched != null) {
                            if (!launched.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                                throw new TimeoutException("프로세스 종료 대기 시간 초과");
                            }
                            exitCode = launched.exitValue();
                        } else {
                            ProcessHandle process = window != null ? monitorService.processOf(window) : monitored;

                            if (requireZero) {
                                exitCode = monitorService.awaitExitCode(process, timeoutSeconds);
                            } else {
                                monitorService.awaitProcessExit(process, timeoutSeconds);
                            }
                        }

                        if (requireZero && exitCode != 0) {
                            throw new IllegalStateException("프로세스 종료 코드: " + exitCode);
                        }

                        String message = exitCode == null
                            ? "프로세스 종료 감지"
                            : "프로세스 종료 감지 (종료 코드: " + exitCode + ")";

                        update(runId, "STEP_COMPLETED", currentIndex, step.name(), hwnd, pid, message);
                    }
                    case WINDOW_CLOSED -> {
                        boolean waitForGame = autoClick && monitorExecutable == null;
                        ProcessHandle owner = waitForGame ? launcherProcess
                            : monitored != null ? monitored : launchResult.handle();
                        Path shortcutExecutable = !automatic && action == null && monitorExecutable == null
                            && step.launchType() == RunStepRequest.LaunchType.FILE
                            && step.target().toLowerCase(Locale.ROOT).endsWith(".lnk")
                            && launcherHint != null && !isBlank(launcherHint.executable())
                            ? Path.of(launcherHint.executable()).normalize() : null;
                        if (owner == null && shortcutExecutable == null && launcherHint != null && !isBlank(launcherHint.executable())) {
                            owner = awaitGameLauncher(launcherHint.executable(), beforeProcesses, null);
                        }

                        Set<Long> knownWindows = action != null && launcherProcess != null && monitorExecutable == null
                            ? Set.of() : before;
                        boolean followChildren = monitored == null && launcherProcess == null;
                        Instant childLaunchTime = waitForGame ? gameLaunchTime : followChildren ? launchTime : null;
                        update(runId, "RUNNING", currentIndex, step.name(), null, null,
                            waitForGame ? "런처가 시작한 게임 창 찾는 중" : "실행한 프로그램의 창 찾는 중");
                        Window window = resolveWindow(step, knownWindows, owner, childLaunchTime, waitForGame, shortcutExecutable);
                        update(runId, "WATCHING", currentIndex, step.name(),
                            window.hwnd(), window.pid(), "창 종료 대기");

                        monitorService.awaitCompletion(
                            window, RunStepRequest.Completion.WINDOW_CLOSED, timeoutSeconds
                        );

                        update(runId, "STEP_COMPLETED", currentIndex, step.name(),
                            window.hwnd(), window.pid(), "창 종료 감지 완료");
                    }
                
                }
            }

            terminal = new RunStatusResponse(
                    runId, "COMPLETED", steps.size(), steps.size(),
                    null, null, null, "시퀀스 실행 완료"
                );
            } catch (TimeoutException e) {
                terminal = withState(runs.get(runId), "TIMED_OUT", e.getMessage());
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }

                String message = e.getMessage() == null
                    ? e.getClass().getSimpleName()
                    : e.getMessage();

                terminal = withState(runs.get(runId), "FAILED", message);
            } finally {
                finishRun(runId, terminal);
            }
    }

    // 상태 DTO의 PID는 Integer 유형
    private static Integer toStatusPid(Long pid) {
        return pid == null ? null : Math.toIntExact(pid);
    }

    // 단계별 실행 대상 열기
    private LaunchResult launch(RunStepRequest step, boolean shellProgram)
            throws IOException {

        return switch (step.launchType()) {

            case PROGRAM -> shellProgram
                ? new LaunchResult(null, launcher.openFile(new File(step.target())))
                : new LaunchResult(launcher.openProgram(new File(step.target())));
            case FILE -> new LaunchResult(null, launcher.openFile(new File(step.target())));
            case URL -> new LaunchResult(null, launcher.openUrl(step.target()));

            case NONE -> new LaunchResult(null);
        };
    }

    // 현재 단계의 감시 대상 창 식별
    private Window resolveWindow(
            RunStepRequest step, Set<Long> before, ProcessHandle owner, Instant childLaunchTime, boolean childOnly,
            Path shortcutExecutable)
            throws InterruptedException {

        boolean existing = step.launchType() == RunStepRequest.LaunchType.NONE;
        if (!existing && owner == null && shortcutExecutable == null) {
            throw new IllegalStateException(
                "Windows에서 이 실행 요청의 창을 식별하지 못했습니다. 감시 대상 EXE 또는 '실행 직후'를 지정하세요: " + step.name()
            );
        }

        boolean hasTitle = step.windowTitleContains() != null
            && !step.windowTitleContains().isBlank();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(childOnly ? 90 : 20);
        boolean ambiguous;
        Set<Long> processRoots = new HashSet<>();
        if (owner != null) {
            processRoots.add(owner.pid());
        }

        do {
            List<Window> windows = windowManager.getOpenWindows();
            List<Window> matches;

            if (existing) {
                matches = windows.stream()
                    .filter(window -> matchesStep(window, step, before))
                    .toList();
            } else {
                boolean alive = owner != null && owner.isAlive();
                if (!alive && childLaunchTime == null && shortcutExecutable == null) {
                    throw new IllegalStateException(
                        "창을 찾기 전에 프로세스가 종료됐습니다: " + owner.pid()
                    );
                }

                List<Window> candidates = windows.stream()
                    .filter(window -> !before.contains(window.hwnd()))
                    .filter(window -> !hasTitle || matchesStep(window, step, before))
                    .toList();
                matches = shortcutExecutable == null
                    ? List.of() : findShortcutWindows(shortcutExecutable, windows, before, step, hasTitle);
                if (matches.isEmpty() && alive && !childOnly) {
                    matches = candidates.stream()
                    .filter(window -> Integer.toUnsignedLong(window.pid()) == owner.pid())
                    .toList();
                }
                if (matches.isEmpty() && owner != null && childLaunchTime != null) {
                    // Windows can start the visible app in a child and exit the original process.
                    processRoots.addAll(windowManager.getDescendantProcessIds(processRoots));
                    matches = candidates.stream()
                        .filter(window -> {
                            long pid = Integer.toUnsignedLong(window.pid());
                            return pid != owner.pid() && processRoots.contains(pid) && ProcessHandle.of(pid)
                                .flatMap(process -> process.info().startInstant())
                                .map(started -> !started.isBefore(childLaunchTime))
                                .orElse(false);
                        }).toList();
                }
            }

            if (matches.size() == 1) {
                return matches.getFirst();
            }

            ambiguous = matches.size() > 1;
            Thread.sleep(200);
        } while (System.nanoTime() < deadline);

        if (childOnly && !ambiguous) {
            throw new IllegalStateException("게임 시작 버튼은 실행됐지만 새 게임 창을 확인하지 못했습니다. 필요한 경우 다른 감시 대상에 게임 EXE를 지정하세요.");
        }
        throw new IllegalStateException((ambiguous
            ? "감시 대상 창이 여러 개입니다: "
            : "감시 대상 창을 찾지 못했습니다: ") + step.name());
    }

    private List<Window> findShortcutWindows(
            Path executable, List<Window> windows, Set<Long> before, RunStepRequest step, boolean hasTitle) {
        List<Window> matching = windows.stream()
            .filter(window -> !hasTitle || matchesStep(window, step, Set.of()))
            .filter(window -> windowManager.executablePath(Integer.toUnsignedLong(window.pid()))
                .map(path -> matchesShortcutPath(executable, path)).orElse(false))
            .toList();
        List<Window> opened = matching.stream().filter(window -> !before.contains(window.hwnd())).toList();
        if (!opened.isEmpty() || matching.isEmpty()) {
            return opened;
        }
        long foreground = windowManager.foregroundWindowHandle();
        return matching.stream().filter(window -> window.hwnd() == foreground).toList();
    }

    private static boolean matchesShortcutPath(Path executable, Path windowOwner) {
        if (matchesLauncherPath(executable, windowOwner)) {
            return true;
        }
        // GRYPHLINK starts its visible Games.exe from the installed version folder.
        Path version = windowOwner.getParent();
        Path install = version == null ? null : version.getParent();
        return install != null && install.getFileName() != null
            && install.getFileName().toString().equalsIgnoreCase("GRYPHLINK")
            && (install.equals(executable.getParent()) || version.equals(executable.getParent()))
            && executable.getFileName().toString().equalsIgnoreCase("Launcher.exe")
            && windowOwner.getFileName().toString().equalsIgnoreCase("Games.exe")
            && version.getFileName().toString().matches("\\d+(?:\\.\\d+){1,3}");
    }

    // 창 선택 조건
    private boolean matchesStep(
            Window window,
            RunStepRequest step,
            Set<Long> before) {

        // 기존 HWND를 직접 지정한 경우
        if (step.hwnd() != null) {
            return window.hwnd() == step.hwnd();
        }

        String keyword = step.windowTitleContains();

        if (keyword == null || keyword.isBlank()) {
            return false;
        }

        String title = window.title();

        boolean titleMatches = title != null
            && title.toLowerCase(Locale.ROOT).contains(
                keyword.toLowerCase(Locale.ROOT)
            );

        // 새로 실행한 단계는 신규 HWND만 선택
        boolean newWindow =
            step.launchType()
                == RunStepRequest.LaunchType.NONE
            || !before.contains(window.hwnd());

        return titleMatches && newWindow;
    }

    // 실행 상태 갱신
    private synchronized void update(
            UUID runId,
            String state,
            int stepNumber,
            String stepName,
            Long hwnd,
            Integer pid,
            String message) {

        RunStatusResponse old = runs.get(runId);
        if ("CANCELLING".equals(old.state())) {
            return;
        }
        
        runs.put(
            runId,
            new RunStatusResponse(
                runId, state, stepNumber,
                old.totalSteps(),
                stepName, hwnd, pid, message
            )
        );
    }

    // 시퀀스 요청 검증
    private void validate(SequenceRunRequest request) {

        if (request == null
                || request.steps() == null
                || request.steps().isEmpty()
                || request.steps().size() > 20) {

            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "시퀀스 단계는 1~20개여야 합니다."
            );
        }

        int firstStep = request.firstStepNumber();
        if (firstStep < 1 || firstStep > request.steps().size()) {
            throw badRequest("시작 단계는 1부터 전체 단계 수 사이여야 합니다.");
        }

        for (RunStepRequest step : request.steps().subList(firstStep - 1, request.steps().size())) {

            if (step == null
                    || step.name() == null
                    || step.name().isBlank()
                    || step.launchType() == null
                    || step.completion() == null) {

                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "단계 이름, 실행 유형, 완료 조건은 필수입니다."
                );
            }

            // NONE이 아니면 실행 대상 필요
            if (step.launchType()
                    != RunStepRequest.LaunchType.NONE
                    && (step.target() == null
                        || step.target().isBlank())) {

                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "실행 대상 경로 또는 URL이 필요합니다."
                );
            }

            // 기존 창 감시에는 종료 조건 필요
            if (step.launchType()
                    == RunStepRequest.LaunchType.NONE
                    && step.completion()
                    == RunStepRequest.Completion.STARTED) {

                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "기존 창 감시에는 종료 조건을 지정하세요."
                );
            }

            // HWND 직접 지정은 기존 창에만 허용
            if (step.hwnd() != null
                    && step.launchType()
                    != RunStepRequest.LaunchType.NONE) {

                throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "HWND 직접 지정은 기존 창 감시에만 사용하세요."
                );
            }
            
            if (step.completionTimeoutSeconds() != null
                    && step.completionTimeoutSeconds() <= 0) {
                throw badRequest("종료 대기 시간은 1초 이상이어야 합니다.");
            }
            
            if (Boolean.TRUE.equals(step.requireZeroExitCode())
                    && step.completion() != RunStepRequest.Completion.PROCESS_EXITED) {
                throw badRequest("종료 코드 검사는 PROCESS_EXITED에서만 사용할 수 있습니다.");
            }
            
            // FILE/URL 실행은 프로세스 핸들을 보장하지 않음
            validateMonitorTarget(step);
        }
    }

    
    private void validateMonitorTarget(RunStepRequest step) {
        boolean existing = step.launchType() == RunStepRequest.LaunchType.NONE;
        String executable = step.monitorExecutable();
        RunStepRequest.LauncherAction action = step.launcherAction();
        boolean automatic = Boolean.TRUE.equals(step.gameLauncher());
        if (automatic && existing) {
            throw badRequest("런처에서 게임을 시작하려면 실행 파일이나 실행 주소를 지정하세요.");
        }

        if (executable != null) {
            if (existing) {
                throw badRequest("NONE 유형에서는 기존 창을 지정하세요.");
            }
            requireAbsolutePath(executable, "감시 대상");
        }

        if (action != null) {
            if (existing || isBlank(action.automationId()) && isBlank(action.buttonName())) {
                throw badRequest("실행 단계에서 사용할 런처 시작 버튼을 지정하세요.");
            }
            requireAbsolutePath(launcherExecutable(step), "런처");
        }

        boolean hasTitle = step.windowTitleContains() != null
            && !step.windowTitleContains().isBlank();

        if (existing && step.hwnd() == null && !hasTitle) {
            throw badRequest("기존 창 감시에는 HWND 또는 창 제목이 필요합니다.");
        }

        boolean shellLaunch = step.launchType() == RunStepRequest.LaunchType.FILE
            || step.launchType() == RunStepRequest.LaunchType.URL;

        if (shellLaunch && step.completion() == RunStepRequest.Completion.PROCESS_EXITED
                && executable == null && action == null && !automatic) {
            throw badRequest("FILE/URL 실행 후 종료를 감시하려면 감시 대상 EXE가 필요합니다.");
        }
    }

    private static String launcherExecutable(RunStepRequest step) {
        String executable = step.launcherAction().executable();
        if ((executable == null || executable.isBlank())
                && step.launchType() == RunStepRequest.LaunchType.PROGRAM) {
            return step.target();
        }
        return executable;
    }

    private static void requireAbsolutePath(String value, String field) {
        try {
            if (value != null && !value.isBlank() && Path.of(value).isAbsolute()) {
                return;
            }
        } catch (InvalidPathException e) {
            throw badRequest(field + " 경로 형식이 올바르지 않습니다.");
        }
        throw badRequest(field + "의 절대 경로가 필요합니다.");
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private ProcessHandle awaitGameLauncher(String executable, Set<ProcessHandle> before, ProcessHandle launch)
            throws InterruptedException {
        Path expected = Path.of(executable).normalize();
        String fileName = expected.getFileName().toString().toLowerCase(Locale.ROOT);
        boolean reusable = !Set.of(
            "explorer.exe", "cmd.exe", "powershell.exe", "pwsh.exe", "wscript.exe", "cscript.exe", "rundll32.exe"
        ).contains(fileName);
        long start = System.nanoTime();
        boolean ambiguous = false;
        do {
            List<ProcessHandle> visible = windowManager.getLauncherWindows().stream()
                .map(window -> Integer.toUnsignedLong(window.pid()))
                .distinct()
                .flatMap(pid -> ProcessHandle.of(pid).stream())
                .filter(process -> windowManager.executablePath(process.pid())
                    .map(path -> matchesLauncherPath(expected, path)).orElse(false))
                .filter(ProcessHandle::isAlive)
                .toList();
            if (launch != null && visible.contains(launch)) {
                return launch;
            }
            List<ProcessHandle> opened = visible.stream().filter(process -> !before.contains(process)).toList();
            if (opened.size() == 1) {
                return opened.getFirst();
            }
            if (opened.isEmpty() && reusable && visible.size() == 1
                    && System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(2)) {
                return visible.getFirst();
            }
            ambiguous = opened.size() > 1 || (opened.isEmpty() && reusable && visible.size() > 1);
            Thread.sleep(200);
        } while (System.nanoTime() - start < TimeUnit.SECONDS.toNanos(30));

        throw new IllegalStateException(ambiguous
            ? "등록한 파일과 연결되는 런처 창이 여러 개입니다."
            : "등록한 파일과 연결되는 런처 창을 찾지 못했습니다: " + expected.getFileName());
    }

    private static boolean matchesLauncherPath(Path expected, Path actual) {
        if (expected.equals(actual)) {
            return true;
        }
        Path directory = actual.getParent();
        return directory != null && directory.getFileName() != null && expected.getParent() != null
            && expected.getParent().equals(directory.getParent())
            && expected.getFileName().toString().equalsIgnoreCase(actual.getFileName().toString())
            && directory.getFileName().toString().matches("\\d+(?:\\.\\d+){1,3}");
    }
    
    
    
    
    private static ProcessHandle awaitExecutable(
            String executable, Set<ProcessHandle> excluded, long timeoutSeconds)
            throws InterruptedException {

        Path expected = Path.of(executable).normalize();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);

        do {
            ProcessHandle process = findExecutable(expected, excluded);
            if (process != null) {
                return process;
            }

            Thread.sleep(200);
        } while (System.nanoTime() < deadline);

        throw new IllegalStateException("실행된 프로세스를 찾지 못했습니다: " + expected);
    }

    private static ProcessHandle findExecutable(Path expected, Set<ProcessHandle> excluded) {
        try (var processes = ProcessHandle.allProcesses()) {
            List<ProcessHandle> matches = processes
                .filter(process -> !excluded.contains(process))
                .filter(process -> process.info().command()
                    .map(path -> expected.equals(Path.of(path).normalize()))
                    .orElse(false))
                .filter(ProcessHandle::isAlive)
                .limit(2)
                .toList();
            if (matches.size() > 1) {
                throw new IllegalStateException(
                    "실행 파일에 해당하는 프로세스가 여러 개입니다: " + expected
                );
            }
            return matches.isEmpty() ? null : matches.getFirst();
        }
    }
    
    
    public synchronized RunStatusResponse cancel(UUID runId) {
        RunStatusResponse current = getStatus(runId);

        if (!runId.equals(activeRunId)
                || switch (current.state()) {
                    case "COMPLETED", "FAILED", "TIMED_OUT",
                         "CANCELLED", "CANCELLING" -> true;
                    default -> false;
                }) {
            return current;
        }

        RunStatusResponse cancelling = withState(
            current, "CANCELLING", "시퀀스 취소 중"
        );
        runs.put(runId, cancelling);

        if (runner != null) {
            runner.interrupt();
        }

        return cancelling;
    }

    private void checkCancellation(UUID runId) throws InterruptedException {
        if (Thread.currentThread().isInterrupted()
                || "CANCELLING".equals(runs.get(runId).state())) {
            throw new InterruptedException("시퀀스 취소 요청");
        }
    }

    private synchronized void finishRun(UUID runId, RunStatusResponse terminal) {
        RunStatusResponse current = runs.get(runId);

        if ("CANCELLING".equals(current.state())) {
            terminal = withState(current, "CANCELLED", "시퀀스 취소 완료");
        } else if (terminal == null) {
            terminal = withState(current, "FAILED", "시퀀스가 예기치 않게 중단됐습니다.");
        }

        runner = null;
        activeRunId = null;
        runs.put(runId, terminal);

        completedRuns.addLast(runId);
        while (completedRuns.size() > RunHistory.LIMIT) {
            runs.remove(completedRuns.removeFirst());
        }

        history.save(completedRuns.stream().map(runs::get).toList());
    }

    private static RunStatusResponse withState(
            RunStatusResponse current, String state, String message) {

        return new RunStatusResponse(
            current.runId(), state, current.stepNumber(), current.totalSteps(),
            current.stepName(), current.hwnd(), current.pid(), message
        );
    }

    @PreDestroy
    public synchronized void shutdown() {
        if (activeRunId != null) {
            cancel(activeRunId);
        }

        executor.shutdown();
    }
}

