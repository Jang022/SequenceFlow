
package sequenceflow;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;
import javax.swing.JFileChooser;

import sequenceflow.TargetLauncher.TargetLauncher;
import sequenceflow.window.Window;
import sequenceflow.window.WindowManager;
import sequenceflow.window.WindowMonitor;

public class Main {

    public static void main(String[] args) {
        Scanner scanner = new Scanner(System.in);
        WindowManager windowManager = new WindowManager();

        // 1. 실행 중인 메모장 창 검색
        List<Window> notepads = new ArrayList<>();

        for (Window window : windowManager.getOpenWindows()) {

            String title = window.title().toLowerCase();

            if (title.contains("메모장")
                    || title.contains("notepad")) {
                notepads.add(window);
            }
        }

        if (notepads.isEmpty()) {
            System.out.println("실행 중인 메모장이 없습니다.");
            return;
        }

        System.out.println("===== 메모장 목록 =====");

        for (int i = 0; i < notepads.size(); i++) {
            Window window = notepads.get(i);

            System.out.printf(
                "%d. %s (PID: %d, HWND: %d)%n",
                i + 1,
                window.title(),
                window.pid(),
                window.hwnd()
            );
        }

        // 2. 감시할 메모장 선택
        Window target;

        

        System.out.print("감시할 메모장 번호: ");

        if (!scanner.hasNextInt()) {
            System.out.println("숫자를 입력해야 합니다.");
            return;
        }

        int index = scanner.nextInt() - 1;
        scanner.nextLine();
        
        if (index < 0 || index >= notepads.size()) {
            System.out.println("잘못된 번호입니다.");
            return;
        }

        target = notepads.get(index);
        
        
        // 3. 실행할 프로그램 또는 웹페이지 선택
        TargetLauncher launcher = new TargetLauncher();

        

        System.out.println("1. 프로그램 또는 파일 열기");
        System.out.println("2. 웹페이지 열기");
        System.out.print("실행 대상 선택: ");
        
        String type = scanner.nextLine();

        String url = null;
        File selectedFile = null;

        if (type.equals("1")) {

            JFileChooser chooser = new JFileChooser();
            chooser.setDialogTitle("실행할 파일 또는 프로그램 선택");
            chooser.setFileSelectionMode(
                JFileChooser.FILES_AND_DIRECTORIES
            );

            if (chooser.showOpenDialog(null)
                    != JFileChooser.APPROVE_OPTION) {
                return;
            }

            selectedFile = chooser.getSelectedFile();

        } else if (type.equals("2")) {

            System.out.print("URL 입력: ");
            url = scanner.nextLine();

        } else {
            System.out.println("잘못된 선택입니다.");
            return;
        }

        // 기존 WindowMonitor 활용
        WindowMonitor monitor = new WindowMonitor();

        monitor.waitForWindowClose(target.hwnd());

        // 메모장 창 종료 후 실행
        try {

            if (type.equals("2")) {

                launcher.openUrl(url);

            } else if (selectedFile != null) {

                if (selectedFile.getName().toLowerCase().endsWith(".exe")) {
                    launcher.openProgram(selectedFile);
                } else {
                    launcher.openFile(selectedFile);
                }
            }

            System.out.println("다음 항목 실행 요청 완료");

        } catch (IOException e) {
            System.err.println("실행 실패: " + e.getMessage());
        }
    }
}
