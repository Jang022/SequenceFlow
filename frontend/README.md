# SequenceFlow Windows 위젯

Windows 바탕 화면 오른쪽에 띄우는 SequenceFlow 위젯입니다. 가장자리를 끌어 크기를 바꿀 수 있고, 상단의 ◆ 버튼으로 항상 위에 표시할지 전환할 수 있습니다. 다음에 실행할 때 마지막 크기로 오른쪽에 열립니다.

## 실행

프로젝트 루트의 **SequenceFlow.exe**를 더블클릭하면 Spring Boot와 Windows 위젯이 열립니다. 실행기가 시작한 서버는 위젯을 닫으면 함께 종료됩니다. Java 21 이상과 빌드된 `app/build/libs/app.jar`가 필요합니다. 실행 파일을 다시 만들려면 프로젝트 루트에서 `powershell.exe -NoProfile -File .\frontend\desktop\Build-Launcher.ps1`을 실행하세요.

### 개발 중 직접 실행

1. 프로젝트 루트에서 `.\gradlew.bat :app:bootRun`을 실행합니다. Gradle이 npm으로 React 화면을 빌드합니다. 배포용으로는 `.\gradlew.bat :app:bootJar`로 만든 `app/build/libs/app.jar`를 실행할 수 있습니다.
2. 새 PowerShell 창에서 프로젝트 루트로 이동한 후 `powershell.exe -NoProfile -STA -File .\frontend\desktop\Start-Widget.ps1`을 실행합니다. 첫 실행에서 Windows용 Microsoft WebView2 구성 요소를 받아야 할 수 있습니다.

Spring Boot가 `http://127.0.0.1:8080/widget`에 위젯 화면을 제공하고, 같은 포트에서 파일 검색과 시퀀스 실행을 처리합니다. 첫 전환 시 기존 위젯의 로컬 저장 데이터를 가져옵니다.

## 파일 목록과 실행

- **시퀀스** 탭에서 이름을 클릭하면 1단계부터 실행합니다. 중간부터 시작하려면 오른쪽 화살표로 구성을 펼치거나 **구성 편집**을 열고, **시작 단계**를 고른 뒤 **실행**을 누르세요.
- 시퀀스 편집에서 실행 단계 아래의 **파일 추가**를 눌러 목록을 엽니다. 파일 이름은 모든 등록 위치에서 검색되며, 검색창에 전체 경로 또는 `https://`·`steam://` 주소를 입력할 수도 있습니다. 검색어를 지우면 위치별로 폴더를 둘러볼 수 있습니다. 결과를 클릭하거나 단계 목록으로 드래그해 추가할 수 있고, 결과가 하나면 Enter로 선택할 수 있습니다. **파일 목록 접기**로 목록을 접고 **완료**를 눌러 편집을 마칩니다.
- 새 단계는 **창이 닫히면** 다음 단계로 진행합니다. 창을 띄우지 않거나 이미 열린 창만 사용하는 대상에는 **실행 직후**를 선택하거나 감시 대상 EXE를 지정하세요.
- 런처 EXE, Windows 바로가기 또는 실행 주소를 단계에 추가한 뒤 **런처에서 게임 시작**을 체크하세요. 실행 시 연결된 창에서 식별 가능한 시작 버튼을 누르고, 런처가 연 게임 창이 닫힐 때까지 기다립니다. 별도 프로그램을 통해 게임이 열리면 **다른 감시 대상**에 게임 EXE를 지정할 수 있습니다. 관리자 권한으로 실행된 런처는 Windows 승인 후 버튼을 호출합니다.
- 구성은 이 Windows 계정의 위젯에 저장됩니다.

Windows 앱, 바탕 화면, 다운로드, 문서, 프로그램 설치 폴더와 연결된 로컬 드라이브가 기본 파일 위치입니다. `D:` 같은 드라이브나 `D:\Games` 같은 폴더의 전체 경로를 입력해 바로 이동할 수 있습니다. 목록을 원하는 경로로 바꾸려면 실행 전에 PowerShell에서 설정합니다.

```powershell
$env:SEQUENCEFLOW_LIBRARY_ROOTS = 'D:\Games;C:\Tools'
.\gradlew.bat :app:bootRun
```
