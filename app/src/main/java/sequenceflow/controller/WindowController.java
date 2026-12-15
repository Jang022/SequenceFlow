package sequenceflow.controller;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import sequenceflow.service.WindowService;
import sequenceflow.dto.WindowResponse;


@RequestMapping("/api/windows")
@RestController
public class WindowController {
	
	private final sequenceflow.service.WindowService windowService;
	
	public WindowController(sequenceflow.service.WindowService windowService) {
		this.windowService = windowService;
	}
	
	@GetMapping
	public List<WindowResponse> getWindows(){
		return windowService.getOpenWindows();
	}
	

}
