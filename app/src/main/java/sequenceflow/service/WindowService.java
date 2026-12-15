package sequenceflow.service;

import java.util.List;

import org.springframework.stereotype.Service;

import sequenceflow.dto.WindowResponse;
import sequenceflow.window.WindowManager;

@Service
public class WindowService {
	private final WindowManager windowManger = new WindowManager();
	
	public List<WindowResponse> getOpenWindows() {
		return windowManger.getOpenWindows()
				.stream()
				.map(window -> new WindowResponse(
						window.hwnd(),
						window.pid(),
						window.title()))
				.toList();
		
	}
	
	
}
