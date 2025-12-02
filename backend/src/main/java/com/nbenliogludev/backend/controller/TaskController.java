package com.nbenliogludev.backend.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nbenliogludev.backend.entity.Task;
import com.nbenliogludev.backend.enums.TaskStatus;
import com.nbenliogludev.backend.repository.TaskRepository;
import com.nbenliogludev.backend.service.TaskService;
import jakarta.persistence.EntityNotFoundException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Task CRUD + status + AI optimize (merge similar tasks into one).
 * - Europe/Istanbul timezone defaults
 * - ISO local datetime format: yyyy-MM-dd'T'HH:mm:ss
 */
@RestController
@RequestMapping("/api/v1/tasks")
@RequiredArgsConstructor
@Slf4j
public class TaskController {

    private static final ZoneId ZONE = ZoneId.of("Europe/Istanbul");
    private static final DateTimeFormatter ISO_LOCAL = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
    private static final DateTimeFormatter UI_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final TaskService taskService;
    private final TaskRepository taskRepository; // used for batch delete & simple updates
    private final @Qualifier("openAiRestClient") RestClient openAi;
    private final ObjectMapper om = new ObjectMapper();

    @Value("${app.ai.model:gpt-4o-mini}")
    private String aiModel;

    /* =========================================================
     * Basic CRUD
     * ========================================================= */

    /** List tasks. Optional date range and status filter. */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<List<TaskDto>> list(
            @RequestParam(value = "startIso", required = false) String startIso,
            @RequestParam(value = "endIso",   required = false) String endIso,
            @RequestParam(value = "status",   required = false) TaskStatus status
    ) {
        List<Task> items;
        LocalDateTime s = parseLocal(startIso);
        LocalDateTime e = parseLocal(endIso);

        if (s != null && e != null && e.isAfter(s)) {
            items = taskService.listBetween(s, e);
        } else {
            items = taskService.list();
        }

        if (status != null) {
            items = items.stream().filter(t -> status.equals(t.getStatus())).collect(Collectors.toList());
        }

        return ResponseEntity.ok(items.stream().map(TaskDto::from).toList());
    }

    /** Get one. */
    @GetMapping(path = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<TaskDto> get(@PathVariable Long id) {
        return taskService.get(id)
                .map(TaskDto::from)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** Create. (Defaults status=NOT_STARTED if not set by entity.) */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<TaskDto> create(@Valid @RequestBody CreateTaskRequest req) {
        LocalDateTime s = parseLocal(req.getStartIso());
        LocalDateTime e = parseLocal(req.getEndIso());
        if (s != null && e != null && !e.isAfter(s)) {
            e = s.plusHours(1);
        }
        Task created = taskService.create(req.getDescription(), s, e);
        // If caller sent a status, try to update it (optional)
        if (req.getStatus() != null) {
            try {
                created.setStatus(req.getStatus());
                created = taskRepository.save(created);
            } catch (Exception ignored) {}
        }
        return ResponseEntity.ok(TaskDto.from(created));
    }

    /** Partial update (description/start/end/status). */
    @PatchMapping(path = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<TaskDto> update(@PathVariable Long id, @Valid @RequestBody UpdateTaskRequest req) {
        return taskService.get(id).map(t -> {
            if (StringUtils.hasText(req.getDescription())) t.setDescription(req.getDescription().trim());
            LocalDateTime s = parseLocal(req.getStartIso());
            LocalDateTime e = parseLocal(req.getEndIso());
            if (s != null) t.setStartDate(s);
            if (e != null) {
                if (t.getStartDate() != null && !e.isAfter(t.getStartDate())) {
                    e = t.getStartDate().plusHours(1);
                }
                t.setEndDate(e);
            }
            if (req.getStatus() != null) t.setStatus(req.getStatus());
            Task saved = taskRepository.save(t);
            return ResponseEntity.ok(TaskDto.from(saved));
        }).orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** Change only the status (with optional auto timestamps). */
    @PutMapping(path = "/{id}/status", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<TaskDto> changeStatus(@PathVariable Long id, @Valid @RequestBody UpdateTaskStatusRequest req) {
        boolean auto = req.getAutoTimestamps() == null || req.getAutoTimestamps();
        try {
            Task t = taskService.get(id).orElseThrow(() -> new EntityNotFoundException("Task not found"));
            t.setStatus(req.getStatus());
            if (auto) {
                LocalDateTime now = LocalDateTime.now(ZONE);
                switch (req.getStatus()) {
                    case IN_PROGRESS -> { if (t.getStartDate() == null) t.setStartDate(now); }
                    case DONE        -> { if (t.getEndDate()   == null) t.setEndDate(now); }
                    case NOT_STARTED, CANCELED -> { /* no-op */ }
                }
            }
            t = taskRepository.save(t);
            return ResponseEntity.ok(TaskDto.from(t));
        } catch (EntityNotFoundException e) {
            return ResponseEntity.notFound().build();
        }
    }

    /** Delete. */
    @DeleteMapping(path = "/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        if (taskService.get(id).isEmpty()) return ResponseEntity.notFound().build();
        taskRepository.deleteById(id);
        return ResponseEntity.noContent().build();
    }

    /* =========================================================
     * AI Optimize (merge similar -> one task, delete originals)
     * ========================================================= */

    /**
     * Create ONE optimized task from a set of similar tasks using AI, then delete the originals.
     * Body: { "taskIds": [1,2,3] }
     */
    @PostMapping(
            path = "/optimize",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<OptimizeTasksResponse> optimize(@Valid @RequestBody OptimizeTasksRequest req) {
        List<Long> ids = req.taskIds == null ? List.of()
                : req.taskIds.stream().filter(Objects::nonNull).distinct().toList();

        if (ids.size() < 2) {
            return ResponseEntity.badRequest().body(
                    OptimizeTasksResponse.error("En az iki görev ID’si gönderilmelidir.")
            );
        }

        // Load existing tasks; skip not found
        List<Task> sources = new ArrayList<>();
        for (Long id : ids) taskService.get(id).ifPresent(sources::add);
        if (sources.size() < 2) {
            return ResponseEntity.badRequest().body(
                    OptimizeTasksResponse.error("Birleştirme için yeterli görev bulunamadı.")
            );
        }

        // Build AI payload: compact array of {id, description, startIso, endIso}
        List<Map<String, Object>> arr = sources.stream()
                .map(t -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", t.getId());
                    m.put("description", safe(t.getDescription()));
                    m.put("startIso", t.getStartDate() == null ? null : t.getStartDate().format(ISO_LOCAL));
                    m.put("endIso",   t.getEndDate()   == null ? null : t.getEndDate().format(ISO_LOCAL));
                    return m;
                })
                .toList();

        Map<String, Object> payload = new HashMap<>();
        payload.put("model", aiModel);
        payload.put("temperature", 0.2);

        String system = """
            You consolidate multiple to-do tasks into ONE clean, actionable task.
            Return ONLY strict JSON using the provided schema — no prose.
            Rules:
            - description: a short imperative Turkish title that best represents ALL inputs.
            - startIso/endIso: Europe/Istanbul local "YYYY-MM-DDTHH:MM:SS" (no timezone suffix).
              If exact times vary or are missing, prefer:
                * start = earliest non-null start among inputs (if any),
                * end   = latest  non-null end   among inputs (if any),
              otherwise leave both null and the server will pick a sensible default.
            - Ensure end > start when both are present; if not, keep both null.
            """;

        Map<String, Object> user = new LinkedHashMap<>();
        user.put("nowIso", OffsetDateTime.now(ZONE).toString());
        user.put("tasks", arr);

        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", toJson(user)));
        payload.put("messages", messages);

        // Strict JSON schema expected: { description: string, startIso: string|null, endIso: string|null }
        Map<String, Object> S_OR_NULL = Map.of("type", List.of("string", "null"));
        Map<String, Object> schema = Map.of(
                "type", "object",
                "additionalProperties", false,
                "properties", Map.of(
                        "description", Map.of("type", "string"),
                        "startIso", S_OR_NULL,
                        "endIso",   S_OR_NULL
                ),
                "required", List.of("description", "startIso", "endIso")
        );
        payload.put("response_format", Map.of(
                "type", "json_schema",
                "json_schema", Map.of("name", "merge_task", "schema", schema, "strict", true)
        ));

        String mergedDesc;
        LocalDateTime mergedStart = null;
        LocalDateTime mergedEnd   = null;

        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> resp = openAi.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(Map.class);

            JsonNode root = om.valueToTree(resp);
            String content = root.path("choices").path(0).path("message").path("content").asText(null);

            if (!StringUtils.hasText(content)) {
                var fb = fallbackMerge(sources);
                mergedDesc = fb.description; mergedStart = fb.start; mergedEnd = fb.end;
            } else {
                JsonNode out = om.readTree(content);
                mergedDesc  = safe(out.path("description").asText());
                mergedStart = parseLocalFlexible(out.path("startIso").isNull() ? null : out.path("startIso").asText());
                mergedEnd   = parseLocalFlexible(out.path("endIso").isNull() ? null : out.path("endIso").asText());

                var fixed = ensureValidWindow(mergedStart, mergedEnd, sources);
                mergedStart = fixed.start;
                mergedEnd   = fixed.end;
            }
        } catch (RestClientResponseException e) {
            log.warn("AI optimize call failed: status={} body={}", e.getRawStatusCode(), e.getResponseBodyAsString());
            var fb = fallbackMerge(sources);
            mergedDesc = fb.description; mergedStart = fb.start; mergedEnd = fb.end;
        } catch (Exception e) {
            log.error("AI optimize error", e);
            var fb = fallbackMerge(sources);
            mergedDesc = fb.description; mergedStart = fb.start; mergedEnd = fb.end;
        }

        // Create the optimized task (status defaults to NOT_STARTED via entity)
        Task created = taskService.create(mergedDesc, mergedStart, mergedEnd);

        // DELETE originals in batch; ensure we do not delete the new one (ids come from client, not including created)
        try {
            taskRepository.deleteAllByIdInBatch(ids);
        } catch (Exception e) {
            log.warn("Batch delete failed, trying iterative delete. err={}", e.toString());
            for (Long id : ids) {
                try { taskRepository.deleteById(id); } catch (Exception ignored) {}
            }
        }

        String msg = "Seçilen görevler birleştirildi ve silindi. Yeni görev (#" + created.getId() + "): "
                + mergedDesc + timeSuffix(mergedStart, mergedEnd);

        return ResponseEntity.ok(
                OptimizeTasksResponse.ok(TaskDto.from(created), ids, msg)
        );
    }

    /* =========================================================
     * Helpers
     * ========================================================= */

    private String toJson(Object o) { try { return om.writeValueAsString(o); } catch (Exception e) { return "{}"; } }

    private String safe(String s) { return s == null ? "" : s.trim(); }

    private static LocalDateTime parseLocal(String iso) {
        if (iso == null || iso.isBlank()) return null;
        try { return LocalDateTime.parse(iso, ISO_LOCAL); }
        catch (DateTimeParseException e) { return null; }
    }

    private static LocalDateTime parseLocalFlexible(String iso) {
        if (iso == null || iso.isBlank()) return null;
        LocalDateTime local = parseLocal(iso);
        if (local != null) return local;
        try {
            OffsetDateTime odt = OffsetDateTime.parse(iso);
            return odt.atZoneSameInstant(ZONE).toLocalDateTime();
        } catch (Exception ignored) {
            return null;
        }
    }

    private String timeSuffix(LocalDateTime start, LocalDateTime end) {
        if (start == null && end == null) return "";
        if (start != null && end != null) return " — " + start.format(UI_FMT) + " → " + end.format(UI_FMT);
        if (start != null) return " — " + start.format(UI_FMT);
        return " — " + end.format(UI_FMT);
    }

    /** Ensure end > start if both present; otherwise derive a sensible window from sources or now. */
    private Window ensureValidWindow(LocalDateTime start, LocalDateTime end, List<Task> sources) {
        if (start != null && end != null && end.isAfter(start)) {
            return new Window(start, end);
        }
        LocalDateTime earliestStart = sources.stream().map(Task::getStartDate).filter(Objects::nonNull).min(LocalDateTime::compareTo).orElse(null);
        LocalDateTime latestEnd     = sources.stream().map(Task::getEndDate)  .filter(Objects::nonNull).max(LocalDateTime::compareTo).orElse(null);

        if (earliestStart != null && latestEnd != null && latestEnd.isAfter(earliestStart)) {
            return new Window(earliestStart, latestEnd);
        }
        if (earliestStart != null) return new Window(earliestStart, earliestStart.plusHours(1));
        if (latestEnd != null)     return new Window(latestEnd.minusHours(1), latestEnd);

        LocalDateTime now = LocalDateTime.now(ZONE);
        return new Window(now, now.plusHours(1));
    }

    private MergeResult fallbackMerge(List<Task> src) {
        // Pick most frequent non-empty description; else default
        Map<String, Integer> freq = new HashMap<>();
        for (Task t : src) {
            String d = safe(t.getDescription());
            if (!d.isBlank()) freq.put(d, freq.getOrDefault(d, 0) + 1);
        }
        String desc = freq.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse("Birleştirilmiş görev");

        // Window: earliest start to latest end (or sensible default)
        LocalDateTime earliestStart = src.stream().map(Task::getStartDate).filter(Objects::nonNull).min(LocalDateTime::compareTo).orElse(null);
        LocalDateTime latestEnd     = src.stream().map(Task::getEndDate)  .filter(Objects::nonNull).max(LocalDateTime::compareTo).orElse(null);

        LocalDateTime s = earliestStart;
        LocalDateTime e = latestEnd;
        if (s == null && e == null) {
            s = LocalDateTime.now(ZONE);
            e = s.plusHours(1);
        } else if (s == null) {
            s = e.minusHours(1);
        } else if (e == null || !e.isAfter(s)) {
            e = s.plusHours(1);
        }
        return new MergeResult(desc, s, e);
    }

    /* =========================================================
     * DTOs
     * ========================================================= */

    @Data
    public static class CreateTaskRequest {
        @NotBlank
        private String description;
        private String startIso; // yyyy-MM-ddTHH:mm:ss (local)
        private String endIso;   // yyyy-MM-ddTHH:mm:ss (local)
        private TaskStatus status; // optional (defaults to NOT_STARTED if null)
    }

    @Data
    public static class UpdateTaskRequest {
        private String description;
        private String startIso;
        private String endIso;
        private TaskStatus status;
    }

    @Data
    public static class UpdateTaskStatusRequest {
        @NotNull
        private TaskStatus status;
        /** true => auto set start/end when moving to IN_PROGRESS/DONE (default: true) */
        private Boolean autoTimestamps;
    }

    public static record TaskDto(
            Long id,
            String description,
            TaskStatus status,
            LocalDateTime createDate,
            LocalDateTime startDate,
            LocalDateTime endDate
    ) {
        public static TaskDto from(Task t) {
            return new TaskDto(
                    t.getId(),
                    t.getDescription(),
                    t.getStatus(),
                    t.getCreateDate(),
                    t.getStartDate(),
                    t.getEndDate()
            );
        }
    }

    public static class OptimizeTasksRequest {
        @NotEmpty
        public List<Long> taskIds;
        public List<Long> getTaskIds() { return taskIds; }
        public void setTaskIds(List<Long> taskIds) { this.taskIds = taskIds; }
    }

    public static class OptimizeTasksResponse {
        public String message;
        public TaskDto newTask;
        public List<Long> deletedIds;

        public static OptimizeTasksResponse ok(TaskDto newTask, List<Long> deletedIds, String message) {
            OptimizeTasksResponse r = new OptimizeTasksResponse();
            r.newTask = newTask;
            r.deletedIds = deletedIds;
            r.message = message;
            return r;
        }

        public static OptimizeTasksResponse error(String message) {
            OptimizeTasksResponse r = new OptimizeTasksResponse();
            r.message = message;
            r.deletedIds = List.of();
            r.newTask = null;
            return r;
        }
    }

    /* =========================================================
     * Tiny structs
     * ========================================================= */
    private record MergeResult(String description, LocalDateTime start, LocalDateTime end) {}
    private record Window(LocalDateTime start, LocalDateTime end) {}
}
