package com.nbenliogludev.backend.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nbenliogludev.backend.dto.request.PromptActionRequest;
import com.nbenliogludev.backend.dto.request.PromptImproveRequest;
import com.nbenliogludev.backend.dto.response.PromptActionResponse;
import com.nbenliogludev.backend.dto.response.PromptImproveResponse;
import com.nbenliogludev.backend.entity.Note;
import com.nbenliogludev.backend.entity.Task;
import com.nbenliogludev.backend.service.NoteService;
import com.nbenliogludev.backend.service.PromptActionService;
import com.nbenliogludev.backend.service.PromptImproveService;
import com.nbenliogludev.backend.service.TaskService;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.multipart.MultipartFile;

import java.text.Normalizer;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.stream.Collectors;
import java.util.Base64;

/**
 * Routes free-form Turkish prompts to actions (task/note create, list, chat).
 * Also supports extracting tasks from an uploaded photo and creating them.
 *
 * - Detects similar tasks with AI
 * - Distinguishes accidental duplicates vs routines with AI
 * - For routines, generates contextual AI advice (TR)
 */
@RestController
@RequestMapping("/api/v1/prompt")
@Slf4j
public class PromptController {

    private static final ZoneId ZONE = ZoneId.of("Europe/Istanbul");
    private static final DateTimeFormatter UI_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter ISO_LOCAL = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final PromptImproveService promptImproveService;
    private final PromptActionService promptActionService;
    private final TaskService taskService;
    private final NoteService noteService;

    private final RestClient openAi; // AI calls (similarity, routine advice, vision OCR)
    private final ObjectMapper om = new ObjectMapper();

    @Value("${app.ai.model:gpt-4o-mini}")
    private String aiModel;

    public PromptController(
            PromptImproveService promptImproveService,
            PromptActionService promptActionService,
            TaskService taskService,
            NoteService noteService,
            @Qualifier("openAiRestClient") RestClient openAi
    ) {
        this.promptImproveService = promptImproveService;
        this.promptActionService = promptActionService;
        this.taskService = taskService;
        this.noteService = noteService;
        this.openAi = openAi;
    }

    /* ========================= /improve ========================= */

    @PostMapping(path = "/improve", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PromptImproveResponse> improve(@Valid @RequestBody PromptImproveRequest request) {
        String improved = promptImproveService.improve(request.getPrompt());
        return ResponseEntity.ok(new PromptImproveResponse(improved));
    }

    /* =========================== /act =========================== */

    @PostMapping(path = "/act", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PromptActionResponse> act(@Valid @RequestBody PromptActionRequest request) {
        var routed = promptActionService.route(request.getPrompt());

        switch (routed.action()) {

            case CREATE_TASK -> {
                LocalDateTime start = parseIso(routed.taskStartIso());
                LocalDateTime end   = parseIso(routed.taskEndIso());

                String description = StringUtils.hasText(routed.taskDescription())
                        ? routed.taskDescription()
                        : request.getPrompt();

                // 1) Always create the task
                Task created = taskService.create(description, start, end);

                // 2) Check for similar tasks (AI + heuristic fallback), excluding the newly created one
                List<Task> candidates = taskService.list().stream()
                        .filter(t -> !Objects.equals(t.getId(), created.getId()))
                        .collect(Collectors.toList());

                List<Long> similarIds = findSimilarTaskIdsViaAI(created.getDescription(), candidates);

                if (!similarIds.isEmpty()) {
                    List<Task> similars = candidates.stream()
                            .filter(t -> similarIds.contains(t.getId()))
                            .toList();

                    // 3) Classify: accidental duplicate vs routine
                    RoutineDecision decision = classifyRoutineOrDuplicate(created, similars);

                    // Build payload: include newly created task FIRST
                    List<TaskDto> payload = new ArrayList<>();
                    payload.add(TaskDto.from(created));
                    payload.addAll(similars.stream().map(TaskDto::from).toList());

                    if (decision.kind == RoutineKind.ACCIDENTAL_DUPLICATE) {
                        String msg = "Bu görevler aynı eylemi temsil ediyor. Hepsini tek bir görev ile birleştirip eskilerini silelim mi?";
                        return ResponseEntity.ok(PromptActionResponse.duplicateTask(created.getId(), payload, msg));
                    } else if (decision.kind == RoutineKind.ROUTINE) {
                        String advice = generateRoutineAdvice(created, similars);
                        return ResponseEntity.ok(PromptActionResponse.routineTask(created.getId(), payload, advice));
                    }
                }

                // 4) No similars or 'NONE'
                return ResponseEntity.ok(
                        PromptActionResponse.taskCreated(
                                created.getId(),
                                created.getDescription(),
                                created.getStartDate(),
                                created.getEndDate()
                        )
                );
            }

            case CREATE_NOTE -> {
                // Prefer model-extracted content; fall back to raw prompt.
                String content = StringUtils.hasText(routed.noteContent())
                        ? routed.noteContent()
                        : request.getPrompt();

                Note note = noteService.create(content);
                // Message includes content
                return ResponseEntity.ok(
                        PromptActionResponse.noteCreatedWithContent(note.getId(), content)
                );
            }

            case LIST_TASKS -> {
                LocalDateTime s = parseIso(routed.listStartIso());
                LocalDateTime e = parseIso(routed.listEndIso());
                if (s == null || e == null || !e.isAfter(s)) {
                    LocalDate today = LocalDate.now(ZONE);
                    s = today.atStartOfDay();
                    e = today.plusDays(1).atStartOfDay();
                }

                var tasks = taskService.listBetween(s, e);
                List<TaskDto> dto = tasks.stream().map(TaskDto::from).toList();

                String msg = String.format("%d görev bulundu (%s – %s).", dto.size(), fmt(s), fmt(e));
                return ResponseEntity.ok(PromptActionResponse.tasksListed(dto, msg));
            }

            case LIST_NOTES_BY_DATE -> {
                // RouteResult should expose notesStartIso/notesEndIso in your service impl
                LocalDateTime ns = parseIso(routed.notesStartIso());
                LocalDateTime ne = parseIso(routed.notesEndIso());
                if (ns == null) ns = LocalDate.now(ZONE).atStartOfDay();
                if (ne == null || !ne.isAfter(ns)) ne = ns.plusDays(1);

                var notes = noteService.listByDate(ns.toLocalDate(), ne.toLocalDate());
                List<NoteDto> items = notes.stream().map(NoteDto::from).toList();

                String msg = String.format("%d not bulundu (%s – %s).", items.size(), fmt(ns), fmt(ne));
                return ResponseEntity.ok(PromptActionResponse.notesListed(items, msg));
            }

            case GET_NOTES_BY_CONTENT -> {
                String q = routed.notesQuery();
                var notes = noteService.getByContent(q == null ? "" : q);
                List<NoteDto> items = notes.stream().map(NoteDto::from).toList();

                String msg = String.format("“%s” ifadesiyle %d not bulundu.", q, items.size());
                return ResponseEntity.ok(PromptActionResponse.notesListed(items, msg));
            }

            case CHAT -> {
                String chat = StringUtils.hasText(routed.chatReply())
                        ? routed.chatReply()
                        : "Nasıl yardımcı olabilirim?";
                return ResponseEntity.ok(PromptActionResponse.chat(chat)); // message mirrors chat
            }

            default -> {
                return ResponseEntity.ok(PromptActionResponse.chat("Nasıl yardımcı olabilirim?"));
            }
        }
    }

    /* ====================== NEW: /actWithPhoto ====================== */

    /**
     * Extracts tasks from a user-sent photo (screenshot, hand-written list, etc.),
     * creates them, and returns the created tasks.
     *
     * Parts:
     *  - photo (required): image file
     *  - hint  (optional): short extra guidance for the model ("alışveriş listesi", "takvim ekran görüntüsü", ...)
     */
    @PostMapping(
            path = "/actWithPhoto",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<PromptActionResponse> actWithPhoto(
            @RequestPart("photo") MultipartFile photo,
            @RequestPart(name = "hint", required = false) String hint
    ) {
        if (photo == null || photo.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(PromptActionResponse.chat("Lütfen 'photo' alanında bir görsel yükleyin."));
        }

        String contentType = Optional.ofNullable(photo.getContentType()).orElse("image/jpeg");
        String base64;
        try {
            base64 = Base64.getEncoder().encodeToString(photo.getBytes());
        } catch (Exception e) {
            log.warn("Fotoğraf okunamadı: {}", e.toString());
            return ResponseEntity.ok(PromptActionResponse.chat("Görsel işlenemedi. Lütfen başka bir görsel deneyin."));
        }
        String dataUrl = "data:" + contentType + ";base64," + base64;

        // Vision extraction (Chat Completions multimodal content shape)
        Map<String, Object> payload = new HashMap<>();
        payload.put("model", aiModel);
        payload.put("temperature", 0.2);

        String system = """
            Bir görseldeki (ekran görüntüsü, el yazısı, beyaz tahta, liste vb.) yapılacak işleri (to-do) tespit et.
            Yalnızca KESİN JSON üret. Prose yazma.
            Saat dilimi: Europe/Istanbul. Şu anı referans al.
            Kurallar:
            - tasks: her madde için kısa ve emir kipinde 'description' (TR), ayrıca varsa 'startIso' ve 'endIso' ver.
            - ISO formatı: "YYYY-MM-DDTHH:MM:SS" (offset yazma). Yoksa null bırak.
            - Tarih/saat belirtilmemişse null bırak; sunucu makul varsayılanları atayacak.
            - Yinelenen/aynı anlama gelen maddeleri tek bir maddeye indir.
            - Çok belirsiz/okunamayan satırları atla.
            """;

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));

        String hintText = StringUtils.hasText(hint) ? hint.trim() : "Görselden yapılacak işleri çıkar.";
        List<Map<String, Object>> userParts = new ArrayList<>();
        userParts.add(Map.of("type", "text", "text", hintText));
        userParts.add(Map.of("type", "image_url", "image_url", Map.of("url", dataUrl, "detail", "high")));

        messages.add(Map.of("role", "user", "content", userParts));
        payload.put("messages", messages);

        // Strict JSON schema
        Map<String, Object> S_OR_NULL = Map.of("type", List.of("string", "null"));
        Map<String, Object> schema = Map.of(
                "type", "object",
                "additionalProperties", false,
                "properties", Map.of(
                        "tasks", Map.of(
                                "type", "array",
                                "items", Map.of(
                                        "type", "object",
                                        "additionalProperties", false,
                                        "properties", Map.of(
                                                "description", Map.of("type", "string"),
                                                "startIso", S_OR_NULL,
                                                "endIso",   S_OR_NULL
                                        ),
                                        "required", List.of("description", "startIso", "endIso")
                                )
                        )
                ),
                "required", List.of("tasks")
        );
        payload.put("response_format", Map.of(
                "type", "json_schema",
                "json_schema", Map.of("name", "tasks_from_photo", "schema", schema, "strict", true)
        ));

        List<TaskDto> createdDtos = new ArrayList<>();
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
                return ResponseEntity.ok(PromptActionResponse.chat("Görselde oluşturulacak açık bir görev bulunamadı."));
            }

            JsonNode out = om.readTree(content);
            JsonNode arr = out.path("tasks");
            if (!arr.isArray() || arr.size() == 0) {
                return ResponseEntity.ok(PromptActionResponse.chat("Görselde oluşturulacak açık bir görev bulunamadı."));
            }

            for (JsonNode t : arr) {
                String desc = t.path("description").asText("");
                if (!StringUtils.hasText(desc)) continue;

                LocalDateTime start = parseLocalFlexible(nullIfBlank(t.path("startIso").asText(null)));
                LocalDateTime end   = parseLocalFlexible(nullIfBlank(t.path("endIso").asText(null)));

                // default/repair window
                LocalDateTime now = LocalDateTime.now(ZONE);
                if (start == null && end == null) {
                    start = now;
                    end = start.plusHours(1);
                } else if (start != null && end == null) {
                    end = start.plusHours(1);
                } else if (start == null) {
                    start = end.minusHours(1);
                }
                if (!end.isAfter(start)) {
                    end = start.plusHours(1);
                }

                Task created = taskService.create(desc.trim(), start, end);
                createdDtos.add(TaskDto.from(created));
            }

            if (createdDtos.isEmpty()) {
                return ResponseEntity.ok(PromptActionResponse.chat("Görselden görev çıkarılamadı."));
            }

            String msg = String.format("Fotoğraftan %d görev oluşturuldu.", createdDtos.size());
            return ResponseEntity.ok(PromptActionResponse.tasksListed(createdDtos, msg));

        } catch (RestClientResponseException e) {
            log.warn("AI vision extract failed: status={} body={}", e.getRawStatusCode(), e.getResponseBodyAsString());
            return ResponseEntity.ok(PromptActionResponse.chat("Görsel analizinde hata oluştu. Lütfen daha net bir görsel deneyin."));
        } catch (Exception e) {
            log.error("AI vision extract error", e);
            return ResponseEntity.ok(PromptActionResponse.chat("Görsel işlenemedi. Lütfen tekrar deneyin."));
        }
    }

    /* ==================== AI: Similarity detection ==================== */

    private List<Long> findSimilarTaskIdsViaAI(String newDescription, List<Task> candidates) {
        if (!StringUtils.hasText(newDescription) || candidates.isEmpty()) return List.of();

        // Build compact candidate list
        List<Map<String, Object>> existing = candidates.stream()
                .map(t -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", t.getId());
                    m.put("description", safeText(t.getDescription()));
                    m.put("startIso", t.getStartDate() == null ? null : t.getStartDate().format(ISO_LOCAL));
                    return m;
                })
                .toList();

        Map<String, Object> payload = new HashMap<>();
        payload.put("model", aiModel);
        payload.put("temperature", 0.0);

        String system = """
            You are a precise deduplication engine for to-do tasks.
            Select which existing tasks refer to the *same or highly overlapping real-world action* as the NEW task.
            Be robust to Turkish morphology, diacritics, tense, synonyms.
            Return ONLY strict JSON: {"similarIds":[<integer>...]}
            """;

        Map<String, Object> userContent = new LinkedHashMap<>();
        userContent.put("newTask", Map.of("description", safeText(newDescription)));
        userContent.put("existing", existing);

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", toJson(userContent)));
        payload.put("messages", messages);

        Map<String, Object> schema = Map.of(
                "type", "object",
                "additionalProperties", false,
                "properties", Map.of(
                        "similarIds", Map.of("type", "array", "items", Map.of("type", "integer"))
                ),
                "required", List.of("similarIds")
        );
        payload.put("response_format", Map.of(
                "type", "json_schema",
                "json_schema", Map.of("name", "similar_task_ids", "schema", schema, "strict", true)
        ));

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
            if (!StringUtils.hasText(content)) return heuristicSimilarities(newDescription, candidates);

            JsonNode out = om.readTree(content);
            JsonNode arr = out.path("similarIds");
            if (!arr.isArray()) return List.of();

            List<Long> ids = new ArrayList<>();
            for (JsonNode n : arr) if (n.canConvertToLong()) ids.add(n.asLong());
            return ids;
        } catch (RestClientResponseException e) {
            log.warn("AI duplicate check failed: status={} body={}", e.getRawStatusCode(), e.getResponseBodyAsString());
            return heuristicSimilarities(newDescription, candidates);
        } catch (Exception e) {
            log.error("AI duplicate check error", e);
            return heuristicSimilarities(newDescription, candidates);
        }
    }

    /* ============ AI: routine vs accidental duplicate classification ============ */

    private RoutineDecision classifyRoutineOrDuplicate(Task created, List<Task> similars) {
        List<Map<String, Object>> arr = new ArrayList<>();
        arr.add(taskToMap(created));
        for (Task t : similars) arr.add(taskToMap(t));

        Map<String, Object> payload = new HashMap<>();
        payload.put("model", aiModel);
        payload.put("temperature", 0.0);

        String system = """
            Classify a set of similar Turkish to-do tasks as:
            - ACCIDENTAL_DUPLICATE: near-identical tasks created within a short window (e.g., same day / 24–48h).
            - ROUTINE: similar tasks repeating across multiple distinct days/weeks or having recurrence cues (e.g., "her gün", "daily", "her hafta").
            - NONE: neither.
            Return ONLY strict JSON: {"kind":"ACCIDENTAL_DUPLICATE"|"ROUTINE"|"NONE","advice":null}
            """;

        Map<String, Object> user = new LinkedHashMap<>();
        user.put("timezone", "Europe/Istanbul");
        user.put("nowIso", OffsetDateTime.now(ZONE).toString());
        user.put("tasks", arr);

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", toJson(user)));
        payload.put("messages", messages);

        Map<String, Object> schema = Map.of(
                "type", "object",
                "additionalProperties", false,
                "properties", Map.of(
                        "kind", Map.of("type", "string", "enum", List.of("ACCIDENTAL_DUPLICATE", "ROUTINE", "NONE")),
                        "advice", Map.of("type", List.of("string", "null"))
                ),
                "required", List.of("kind", "advice")
        );
        payload.put("response_format", Map.of(
                "type", "json_schema",
                "json_schema", Map.of("name", "routine_or_duplicate", "schema", schema, "strict", true)
        ));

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
            if (!StringUtils.hasText(content)) return heuristicRoutineDecision(created, similars);

            JsonNode out = om.readTree(content);
            String kindStr = out.path("kind").asText("NONE");

            RoutineKind kind = switch (kindStr) {
                case "ACCIDENTAL_DUPLICATE" -> RoutineKind.ACCIDENTAL_DUPLICATE;
                case "ROUTINE" -> RoutineKind.ROUTINE;
                default -> RoutineKind.NONE;
            };
            return new RoutineDecision(kind, null);
        } catch (RestClientResponseException e) {
            log.warn("AI routine/duplicate classify failed: status={} body={}", e.getRawStatusCode(), e.getResponseBodyAsString());
            return heuristicRoutineDecision(created, similars);
        } catch (Exception e) {
            log.error("AI routine/duplicate classify error", e);
            return heuristicRoutineDecision(created, similars);
        }
    }

    /** Ask AI for concrete Turkish advice for routine; fallback to heuristic bullets. */
    private String generateRoutineAdvice(Task created, List<Task> similars) {
        List<Map<String, Object>> tasks = new ArrayList<>();
        tasks.add(taskToMap(created));
        for (Task t : similars) tasks.add(taskToMap(t));

        Map<String, Object> payload = new HashMap<>();
        payload.put("model", aiModel);
        payload.put("temperature", 0.3);

        String system = """
            You are an expert productivity coach.
            Produce TURKISH, actionable, concise optimization advice (2–4 bullet points) for a ROUTINE to-do pattern.
            Consider batching, subscription/automation, quantity optimization, and propose a concrete recurring schedule (Europe/Istanbul).
            Return ONLY strict JSON: {"advice":"<bulleted text, max ~450 chars>"}
            """;

        Map<String, Object> user = new LinkedHashMap<>();
        user.put("timezone", "Europe/Istanbul");
        user.put("nowIso", OffsetDateTime.now(ZONE).toString());
        user.put("tasks", tasks);

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", toJson(user)));
        payload.put("messages", messages);

        Map<String, Object> schema = Map.of(
                "type", "object",
                "additionalProperties", false,
                "properties", Map.of("advice", Map.of("type", "string")),
                "required", List.of("advice")
        );
        payload.put("response_format", Map.of(
                "type", "json_schema",
                "json_schema", Map.of("name", "routine_advice", "schema", schema, "strict", true)
        ));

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
            if (!StringUtils.hasText(content)) return heuristicRoutineAdvice(created, similars);

            JsonNode out = om.readTree(content);
            String advice = out.path("advice").asText(null);
            if (!StringUtils.hasText(advice)) return heuristicRoutineAdvice(created, similars);

            return advice.trim();
        } catch (Exception e) {
            log.warn("AI routine advice failed, using heuristic. err={}", e.toString());
            return heuristicRoutineAdvice(created, similars);
        }
    }

    /* ========================== Heuristics ========================== */

    private List<Long> heuristicSimilarities(String newDesc, List<Task> candidates) {
        String n1 = normalize(newDesc);
        if (!StringUtils.hasText(n1)) return List.of();

        Set<String> tokens1 = tokenize(n1);
        List<Long> out = new ArrayList<>();
        for (Task t : candidates) {
            String n2 = normalize(t.getDescription());
            if (!StringUtils.hasText(n2)) continue;

            if (n1.equals(n2)) { out.add(t.getId()); continue; }
            if (n1.length() >= 10 && (n2.contains(n1) || n1.contains(n2))) { out.add(t.getId()); continue; }

            Set<String> tokens2 = tokenize(n2);
            if (tokens1.isEmpty() || tokens2.isEmpty()) continue;
            int inter = 0;
            for (String tok : tokens1) if (tokens2.contains(tok)) inter++;
            int union = tokens1.size() + tokens2.size() - inter;
            double jaccard = union == 0 ? 0.0 : (double) inter / union;
            if (jaccard >= 0.6) out.add(t.getId());
        }
        return out;
    }

    private RoutineDecision heuristicRoutineDecision(Task created, List<Task> similars) {
        Set<LocalDate> days = new HashSet<>();
        LocalDate minDay = null, maxDay = null;

        for (Task t : similars) {
            LocalDate d = dateOf(t);
            if (d != null) {
                days.add(d);
                if (minDay == null || d.isBefore(minDay)) minDay = d;
                if (maxDay == null || d.isAfter(maxDay))  maxDay = d;
            }
        }

        boolean hasRecurrenceKeywords = hasRoutineKeywords(created.getDescription()) ||
                similars.stream().anyMatch(x -> hasRoutineKeywords(x.getDescription()));

        long spanDays = (minDay != null && maxDay != null) ? (maxDay.toEpochDay() - minDay.toEpochDay()) : 0;
        boolean manySameDay = similars.stream().anyMatch(t -> {
            LocalDate d = dateOf(t);
            LocalDate c = dateOf(created);
            return d != null && c != null && d.equals(c);
        });

        if ((days.size() >= 3 && spanDays >= 5) || hasRecurrenceKeywords) {
            return new RoutineDecision(RoutineKind.ROUTINE, null);
        }
        if (manySameDay) {
            return new RoutineDecision(RoutineKind.ACCIDENTAL_DUPLICATE, null);
        }
        return new RoutineDecision(RoutineKind.NONE, null);
    }

    private String heuristicRoutineAdvice(Task created, List<Task> similars) {
        List<LocalDateTime> starts = new ArrayList<>();
        if (created.getStartDate() != null) starts.add(created.getStartDate());
        for (Task t : similars) if (t.getStartDate() != null) starts.add(t.getStartDate());

        Map<DayOfWeek, Long> byDow = starts.stream()
                .collect(Collectors.groupingBy(LocalDateTime::getDayOfWeek, Collectors.counting()));
        DayOfWeek bestDow = byDow.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey).orElse(DayOfWeek.MONDAY);

        record HM(int h, int m) {}
        Map<HM, Long> byTime = starts.stream()
                .map(dt -> new HM(dt.getHour(), dt.getMinute()))
                .collect(Collectors.groupingBy(x -> x, Collectors.counting()));
        HM bestTime = byTime.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey).orElse(new HM(9, 0));

        String timeStr = String.format("%02d:%02d", bestTime.h, bestTime.m);
        String dowTr = switch (bestDow) {
            case MONDAY -> "Pazartesi";
            case TUESDAY -> "Salı";
            case WEDNESDAY -> "Çarşamba";
            case THURSDAY -> "Perşembe";
            case FRIDAY -> "Cuma";
            case SATURDAY -> "Cumartesi";
            case SUNDAY -> "Pazar";
        };

        String desc = (created.getDescription() == null) ? "" : created.getDescription().toLowerCase(Locale.ROOT);
        boolean isWater = desc.contains("su") || desc.contains("water") || similars.stream()
                .anyMatch(t -> {
                    String d = t.getDescription() == null ? "" : t.getDescription().toLowerCase(Locale.ROOT);
                    return d.contains("su") || d.contains("water");
                });

        if (isWater) {
            return "• Her gün sipariş yerine haftalık damacana/abonelik planına geçin.\n" +
                    "• Öneri: " + dowTr + " " + timeStr + " için yinelenen hatırlatma oluşturun.\n" +
                    "• Miktarı artırarak (örn. 19L) sipariş sıklığını azaltın.\n" +
                    "• Eve teslim aboneliği maliyet/emeği düşürür.";
        }

        return "• Benzer işleri haftada bir toplu yapın (zaman ve kargo tasarrufu).\n" +
                "• Öneri: " + dowTr + " " + timeStr + " için yinelenen görev/hatırlatma oluşturun.\n" +
                "• Mümkünse abonelik veya otomatik teslimat kullanın.\n" +
                "• Miktarı artırıp sıklığı azaltarak verimi yükseltin.";
    }

    /* =========================== Utilities =========================== */

    private Map<String, Object> taskToMap(Task t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("description", safeText(t.getDescription()));
        m.put("startIso", t.getStartDate() == null ? null : t.getStartDate().format(ISO_LOCAL));
        m.put("endIso",   t.getEndDate()   == null ? null : t.getEndDate().format(ISO_LOCAL));
        return m;
    }

    private String toJson(Object o) { try { return om.writeValueAsString(o); } catch (Exception e) { return "{}"; } }

    private String safeText(String s) { return s == null ? "" : s; }

    private static String fmt(LocalDateTime dt) { return dt == null ? "-" : dt.format(UI_FMT); }

    private static LocalDateTime parseIso(String iso) {
        if (iso == null || iso.isBlank()) return null;
        try { return LocalDateTime.parse(iso); }
        catch (DateTimeParseException e) { return null; }
    }

    private static String nullIfBlank(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }

    private static LocalDateTime parseLocalFlexible(String iso) {
        if (iso == null || iso.isBlank()) return null;
        try { return LocalDateTime.parse(iso, ISO_LOCAL); }
        catch (Exception ignored) {}
        try {
            OffsetDateTime odt = OffsetDateTime.parse(iso);
            return odt.atZoneSameInstant(ZONE).toLocalDateTime();
        } catch (Exception ignored) {
            return null;
        }
    }

    private LocalDate dateOf(Task t) {
        if (t.getStartDate() != null) return t.getStartDate().toLocalDate();
        if (t.getEndDate() != null)   return t.getEndDate().toLocalDate();
        return null;
    }

    private boolean hasRoutineKeywords(String s) {
        if (s == null) return false;
        String x = s.toLowerCase(Locale.ROOT);
        return x.contains("her gün") || x.contains("hergun") || x.contains("daily")
                || x.contains("her hafta") || x.contains("haftalik") || x.contains("haftalık")
                || x.contains("rutin") || x.contains("routine") || x.contains("her ay") || x.contains("aylık") || x.contains("aylik");
    }

    private String normalize(String s) {
        if (s == null) return "";
        String x = s.toLowerCase(Locale.ROOT).trim();
        x = Normalizer.normalize(x, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        x = x.replaceAll("[^a-z0-9ğüşöçı\\s]", " ");
        x = x.replaceAll("\\s+", " ").trim();
        return x;
    }

    private static final Set<String> STOP = Set.of(
            "ve","ile","da","de","ki","mi","bir","bu","su","şu","için","gore",
            "bugun","bugün","yarin","yarın","dun","dün",
            "gorev","görev","yapilacak","yapılacak","not","al"
    );

    private Set<String> tokenize(String s) {
        String[] parts = normalize(s).split("\\s+");
        Set<String> set = new HashSet<>();
        for (String p : parts) {
            if (p.length() <= 1) continue;
            if (STOP.contains(p)) continue;
            set.add(p);
        }
        return set;
    }

    /* ============================ DTOs ============================ */

    public static record TaskDto(Long id, String description, LocalDateTime startDate, LocalDateTime endDate) {
        public static TaskDto from(Task t) {
            return new TaskDto(t.getId(), t.getDescription(), t.getStartDate(), t.getEndDate());
        }
    }

    public static record NoteDto(Long id, String content, LocalDateTime createdAt, LocalDateTime updatedAt) {
        public static NoteDto from(Note n) {
            return new NoteDto(n.getId(), n.getContent(), n.getCreatedAt(), n.getUpdatedAt());
        }
    }

    /* ======================= Small value types ======================= */

    private enum RoutineKind { ACCIDENTAL_DUPLICATE, ROUTINE, NONE }
    private record RoutineDecision(RoutineKind kind, String advice) {}
}
