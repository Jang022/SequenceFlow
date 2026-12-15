package sequenceflow.controller;

import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import sequenceflow.dto.RunStatusResponse;
import sequenceflow.dto.SequenceRunRequest;
import sequenceflow.service.SequenceService;

@RestController
@RequestMapping("/api/sequences")
public class SequenceController {

    private final sequenceflow.service.SequenceService sequenceService;

    public SequenceController(sequenceflow.service.SequenceService sequenceService) {
        this.sequenceService = sequenceService;
    }

    // 시퀀스 실행 요청
    @PostMapping("/run")
    public ResponseEntity<RunStatusResponse> run(
            @RequestBody SequenceRunRequest request) {

        RunStatusResponse status =
            sequenceService.start(request);

        return ResponseEntity.accepted().body(status);
    }

    // 실행 상태 조회
    @GetMapping("/runs/{runId}")
    public RunStatusResponse getStatus(
            @PathVariable UUID runId) {

        return sequenceService.getStatus(runId);
    }
    
    //시퀀스 실행 취소
    @PostMapping("/runs/{runId}/cancel")
    public ResponseEntity<RunStatusResponse> cancel(@PathVariable("runId") UUID runId) {
        RunStatusResponse status = sequenceService.cancel(runId);
        return "CANCELLING".equals(status.state())
            ? ResponseEntity.accepted().body(status)
            : ResponseEntity.ok(status);
    }
}
