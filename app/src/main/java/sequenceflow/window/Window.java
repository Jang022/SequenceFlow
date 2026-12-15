package sequenceflow.window;

public record Window(long hwnd, int pid, String title, int threadId) {
    public Window(long hwnd, int pid, String title) {
        this(hwnd, pid, title, 0);
    }
}