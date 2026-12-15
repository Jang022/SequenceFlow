
package sequenceflow.window;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.User32;
import com.sun.jna.platform.win32.WinUser;
import com.sun.jna.platform.win32.WinDef.HWND;
import com.sun.jna.platform.win32.WinNT.HANDLE;

public class WindowMonitor {

    private final User32 user32 = User32.INSTANCE;

    // Windows 이벤트 상수
    private static final int EVENT_OBJECT_DESTROY = 0x8001;
    private static final int WINEVENT_OUTOFCONTEXT = 0x0000;
    private static final int OBJID_WINDOW = 0;
    private static final int CHILDID_SELF = 0;

    public void waitForWindowClose(long targetHandle) {

        HWND targetHwnd = new HWND(
            Pointer.createConstant(targetHandle)
        );

        // 감시 시작 전에 이미 닫힌 창인지 확인
        if (!user32.IsWindow(targetHwnd)) {
            System.out.println("[이미 닫힌 창] " + targetHandle);
            return;
        }

        // 콜백 객체의 참조를 유지
        WinUser.WinEventProc callback = (
            hook, event, hwnd, idObject, idChild,
            eventThread, eventTime
        ) -> {

            if (hwnd == null || hwnd.getPointer() == null) {
                return;
            }

            // 창 자체의 파괴 이벤트만 처리
            if (idObject.intValue() != OBJID_WINDOW ||
                idChild.intValue() != CHILDID_SELF) {
                return;
            }

            long closedHandle =
                Pointer.nativeValue(hwnd.getPointer());

            if (closedHandle == targetHandle) {

                System.out.println(
                    "[창 닫힘 감지] HWND: " + closedHandle
                );

                // 메시지 루프 종료 요청
                user32.PostQuitMessage(0);
            }
        };

        // 이벤트 후크 등록
        HANDLE hook = user32.SetWinEventHook(
            EVENT_OBJECT_DESTROY,
            EVENT_OBJECT_DESTROY,
            null,
            callback,
            0,
            0,
            WINEVENT_OUTOFCONTEXT
        );

        if (hook == null || hook.getPointer() == null) {
            throw new IllegalStateException(
                "Windows 이벤트 후크 등록 실패"
            );
        }

        System.out.println(
            "[이벤트 감시 시작] HWND: " + targetHandle
        );

        try {
            // 후크 등록 직후 창이 닫혔는지 확인
            if (!user32.IsWindow(targetHwnd)) {
                System.out.println("[창 닫힘 확인]");
                return;
            }

            WinUser.MSG msg = new WinUser.MSG();

            // 이벤트가 발생할 때까지 메시지 대기
            int result;

            while ((result = user32.GetMessage(
                    msg, null, 0, 0)) > 0) {

                user32.TranslateMessage(msg);
                user32.DispatchMessage(msg);
            }

            if (result == -1) {
                throw new IllegalStateException(
                    "Windows 메시지 수신 오류"
                );
            }

        } finally {

            // 감시 종료 시 후크 해제
            user32.UnhookWinEvent(hook);

            // 콜백 참조는 여기까지 유지
            java.lang.ref.Reference.reachabilityFence(callback);

            System.out.println("[이벤트 감시 종료]");
        }
    }
}
