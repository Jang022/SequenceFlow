package sequenceflow.service;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;

import sequenceflow.dto.RunStatusResponse;
import tools.jackson.databind.json.JsonMapper;

//최신 실행 기록 저장
final class RunHistory {
	//저장 한도 100개
    static final int LIMIT = 100;

    private static final System.Logger LOG =
        System.getLogger(RunHistory.class.getName());

    private final Path file;
    private final JsonMapper json = JsonMapper.builder().build();
    private boolean writable = true;

    RunHistory(Path file) {
        this.file = file;
    }

    List<RunStatusResponse> load() {
        try {
            RunStatusResponse[] records = json.readValue(
                Files.readAllBytes(file), RunStatusResponse[].class
            );

            return Arrays.stream(records)
                .skip(Math.max(0, records.length - LIMIT))
                .toList();
        } catch (NoSuchFileException e) {
            return List.of();
        } catch (IOException | RuntimeException e) {
            writable = false;
            LOG.log(System.Logger.Level.WARNING, "실행 기록 읽기 실패: " + file, e);
            return List.of();
        }
    }

    void save(List<RunStatusResponse> records) {
        if (!writable) {
            return;
        }

        Path temp = null;

        try {
            Path dir = Files.createDirectories(file.getParent());
            temp = Files.createTempFile(dir, "run-history-", ".tmp");
            Files.write(temp, json.writeValueAsBytes(records));

            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "실행 기록 저장 실패: " + file, e);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException e) {
                    LOG.log(System.Logger.Level.WARNING, "임시 기록 정리 실패: " + temp, e);
                }
            }
        }
    }
}