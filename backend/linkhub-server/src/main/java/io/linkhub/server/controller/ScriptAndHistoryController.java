package io.linkhub.server.controller;

import io.linkhub.common.model.ApiResponse;
import io.linkhub.common.model.QueryHistoryEntry;
import io.linkhub.common.model.SavedScript;
import io.linkhub.storage.QueryHistoryRepository;
import io.linkhub.storage.SavedScriptRepository;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ScriptAndHistoryController {

    private final SavedScriptRepository scriptRepository;
    private final QueryHistoryRepository historyRepository;

    public ScriptAndHistoryController(
            SavedScriptRepository scriptRepository,
            QueryHistoryRepository historyRepository
    ) {
        this.scriptRepository = scriptRepository;
        this.historyRepository = historyRepository;
    }

    @GetMapping("/scripts")
    public ApiResponse<List<SavedScript>> listScripts() {
        return ApiResponse.ok(scriptRepository.findAll());
    }

    @PostMapping("/scripts")
    public ApiResponse<SavedScript> saveScript(@RequestBody Map<String, String> body) {
        SavedScript saved = scriptRepository.save(
                body.get("id"),
                body.getOrDefault("title", "Untitled Script"),
                body.getOrDefault("folder", "General"),
                body.get("connectionId"),
                body.getOrDefault("dialect", "sql"),
                body.getOrDefault("content", ""),
                body.get("description")
        );
        return ApiResponse.ok(saved, "Script saved");
    }

    @DeleteMapping("/scripts/{id}")
    public ApiResponse<Void> deleteScript(@PathVariable String id) {
        scriptRepository.delete(id);
        return ApiResponse.ok(null, "Script deleted");
    }

    @GetMapping("/history")
    public ApiResponse<List<QueryHistoryEntry>> listHistory(
            @RequestParam(required = false) String connectionId,
            @RequestParam(defaultValue = "100") int limit
    ) {
        return ApiResponse.ok(historyRepository.findRecent(connectionId, limit));
    }
}
