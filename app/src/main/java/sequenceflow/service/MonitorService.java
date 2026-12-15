package sequenceflow.service;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.ptr.IntByReference;
import org.springframework.stereotype.Service;

import sequenceflow.dto.RunStepRequest.Completion;
import sequenceflow.window.Window;


import com.sun.jna.Native;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinError;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.platform.win32.WinNT.HANDLE;

@Service
public class MonitorService {

    public void awaitCompletion(
            Window target, Completion completion, long timeoutSeconds)
            throws InterruptedException, TimeoutException {

        switch (completion) {
        	case WINDOW_CLOSED -> {
        		User32 user32 = User32.INSTANCE;
        		HWND hwnd = new HWND(Pointer.createConstant(target.hwnd()));
        		IntByReference pid = new IntByReference();

        		await(() -> {
        			int threadId = user32.GetWindowThreadProcessId(hwnd, pid);

        			return threadId == 0
        					|| pid.getValue() != target.pid()
        					|| (target.threadId() != 0 && threadId != target.threadId());
        		}, timeoutSeconds, "창 종료 대기 시간 초과");
        	}
            case PROCESS_EXITED -> awaitProcessExit(processOf(target), timeoutSeconds);
            case STARTED -> { }
        }
    }

    public void awaitProcessExit(ProcessHandle process, long timeoutSeconds)
            throws InterruptedException, TimeoutException {
        await(() -> !process.isAlive(), timeoutSeconds, "프로세스 종료 대기 시간 초과");
    }

    private static void await(
            BooleanSupplier done, long timeoutSeconds, String message)
            throws InterruptedException, TimeoutException {

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);

        while (!done.getAsBoolean()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new TimeoutException(message);
            }

            TimeUnit.NANOSECONDS.sleep(
                Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(200))
            );
        }
    }
    
    public ProcessHandle processOf(Window window) {
        long pid = Integer.toUnsignedLong(window.pid());
        return ProcessHandle.of(pid)
            .orElseThrow(() -> new IllegalStateException(
                "기존 프로세스를 확인할 수 없습니다. PID: " + pid
            ));
    }

    public int awaitExitCode(ProcessHandle process, long timeoutSeconds)
            throws InterruptedException, TimeoutException {

        Kernel32 kernel = Kernel32.INSTANCE;
        HANDLE handle = kernel.OpenProcess(
            WinNT.SYNCHRONIZE | WinNT.PROCESS_QUERY_LIMITED_INFORMATION,
            false, (int) process.pid()
        );

        if (handle == null || handle.getPointer() == null) {
            throw new IllegalStateException(
                "종료 코드 감시 권한을 얻지 못했습니다. PID: " + process.pid()
                    + ", Windows 오류: " + Native.getLastError()
            );
        }

        try {
            if (!process.isAlive()) {
                throw new IllegalStateException(
                    "종료 코드 감시를 시작하기 전에 대상 프로세스가 종료됐습니다."
                );
            }

            await(() -> {
                int result = kernel.WaitForSingleObject(handle, 0);
                if (result == WinBase.WAIT_OBJECT_0) {
                    return true;
                }
                if (result == WinError.WAIT_TIMEOUT) {
                    return false;
                }
                throw new IllegalStateException(
                    "프로세스 대기 실패. Windows 오류: " + Native.getLastError()
                );
            }, timeoutSeconds, "프로세스 종료 대기 시간 초과");

            IntByReference exitCode = new IntByReference();
            if (!kernel.GetExitCodeProcess(handle, exitCode)) {
                throw new IllegalStateException(
                    "종료 코드 조회 실패. Windows 오류: " + Native.getLastError()
                );
            }

            return exitCode.getValue();
        } finally {
            kernel.CloseHandle(handle);
        }
    }
}