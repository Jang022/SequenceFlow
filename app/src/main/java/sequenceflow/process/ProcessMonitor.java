
package sequenceflow.process;

import java.util.concurrent.CompletableFuture;

import com.sun.jna.Native;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinNT.HANDLE;

public class ProcessMonitor {

    private static final int SYNCHRONIZE = 0x00100000;
    private static final int INFINITE = -1;

    private final Kernel32 kernel32 = Kernel32.INSTANCE;

    public CompletableFuture<Void> watchExit(int pid) {

        if (pid <= 0) {
            throw new IllegalArgumentException("잘못된 PID: " + pid);
        }

        // 감시 대상을 먼저 확보
        HANDLE handle = kernel32.OpenProcess(
            SYNCHRONIZE,
            false,
            pid
        );

        if (handle == null || handle.getPointer() == null) {
            throw new IllegalStateException(
                "프로세스 접근 실패. PID: " + pid
                + ", Windows 오류: " + Native.getLastError()
            );
        }

        CompletableFuture<Void> future = new CompletableFuture<>();

        Thread monitorThread = new Thread(() -> {

            try {
                System.out.println("[프로세스 감시 시작] PID: " + pid);

                // 프로세스가 종료될 때까지 OS 수준에서 대기
                int result = kernel32.WaitForSingleObject(
                    handle, INFINITE
                );

                if (result != WinBase.WAIT_OBJECT_0) {
                    throw new IllegalStateException(
                        "프로세스 대기 실패. 결과: " + result
                        + ", Windows 오류: "
                        + Native.getLastError()
                    );
                }

                System.out.println("[프로세스 종료] PID: " + pid);
                future.complete(null);

            } catch (Throwable e) {
                future.completeExceptionally(e);

            } finally {
                kernel32.CloseHandle(handle);
            }

        }, "ProcessMonitor-" + pid);

        monitorThread.setDaemon(true);
        monitorThread.start();

        return future;
    }
}
