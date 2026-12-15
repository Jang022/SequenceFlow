package sequenceflow.window;

import com.sun.jna.Pointer;
import com.sun.jna.Native;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.Tlhelp32;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.platform.win32.WinUser;
import com.sun.jna.platform.win32.WinDef.DWORD;
import com.sun.jna.platform.win32.WinDef.HWND;
import java.util.List;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.Optional;
import java.nio.file.Path;


public class WindowManager {
    
    private final User32 user32 = User32.INSTANCE;
    public static final int WS_EX_TOOLWINDOW = 0x00000080;
    public List<Window> getOpenWindows() {
        return getWindows(false);
    }

    public List<Window> getLauncherWindows() {
        return getWindows(true);
    }

    private List<Window> getWindows(boolean includeUntitled) {
        List<Window> windows = new ArrayList<>();
        boolean success = user32.EnumWindows((hwnd, data) -> {
            //창 존재 여부
            if (!user32.IsWindowVisible(hwnd)) {
               return true;
            }
            //필터 처리
            int exStyle = user32.GetWindowLong(hwnd, WinUser.GWL_EXSTYLE);
            if ((exStyle & WS_EX_TOOLWINDOW) != 0) {
                return true;
            }
            if (user32.GetWindow(hwnd, new DWORD(WinUser.GW_OWNER)) != null) {
                return true;
            }
            //창 제목 불러오기
            int length = user32.GetWindowTextLength(hwnd);
            if (length == 0 && !includeUntitled) {
                return true;
            }
            char [] buffer = new char[length + 1];
            user32.GetWindowText(hwnd, buffer, buffer.length);
            String title = Native.toString(buffer);
            if (title.isBlank() && !includeUntitled) {
                return true;
            }
            //창 PID 불러오기
            IntByReference pidRef = new IntByReference();
            int threadId = user32.GetWindowThreadProcessId(hwnd, pidRef);

            if (threadId == 0) {
                return true;
            }

            long handle = Pointer.nativeValue(hwnd.getPointer());
            windows.add(new Window(handle, pidRef.getValue(), title, threadId));
            return true;
        }, null);

        //창 불러오기 실패 오류처리
        if (!success) {
            throw new IllegalStateException("창 불러오기 실패");
        }

        return windows;


    }

    public Set<Long> getDescendantProcessIds(Set<Long> parentPids) {
        Kernel32 kernel = Kernel32.INSTANCE;
        var snapshot = kernel.CreateToolhelp32Snapshot(Tlhelp32.TH32CS_SNAPPROCESS, new DWORD(0));
        if (WinBase.INVALID_HANDLE_VALUE.equals(snapshot)) {
            return Set.of();
        }

        var childrenByParent = new HashMap<Long, List<Long>>();
        try {
            var process = new Tlhelp32.PROCESSENTRY32();
            if (kernel.Process32First(snapshot, process)) {
                do {
                    childrenByParent.computeIfAbsent(process.th32ParentProcessID.longValue(), ignored -> new ArrayList<>())
                        .add(process.th32ProcessID.longValue());
                } while (kernel.Process32Next(snapshot, process));
            }
        } finally {
            kernel.CloseHandle(snapshot);
        }

        var descendants = new HashSet<>(parentPids);
        var queue = new ArrayDeque<>(parentPids);
        while (!queue.isEmpty()) {
            for (long child : childrenByParent.getOrDefault(queue.remove(), List.of())) {
                if (descendants.add(child)) {
                    queue.add(child);
                }
            }
        }
        descendants.removeAll(parentPids);
        return descendants;
    }

    public Optional<Path> executablePath(long pid) {
        Kernel32 kernel = Kernel32.INSTANCE;
        var process = kernel.OpenProcess(WinNT.PROCESS_QUERY_LIMITED_INFORMATION, false, (int) pid);
        if (process == null) {
            return Optional.empty();
        }
        try {
            char[] path = new char[32768];
            var length = new IntByReference(path.length);
            return kernel.QueryFullProcessImageName(process, 0, path, length)
                ? Optional.of(Path.of(new String(path, 0, length.getValue())).normalize())
                : Optional.empty();
        } finally {
            kernel.CloseHandle(process);
        }
    }

    //핸들 유효 여부
    public long foregroundWindowHandle() {
        HWND window = user32.GetForegroundWindow();
        return window == null ? 0 : Pointer.nativeValue(window.getPointer());
    }

    public boolean isWindowOpen(long handle) {
        HWND hWnd = new HWND(Pointer.createConstant(handle));
        return user32.IsWindow(hWnd);
    }

}
