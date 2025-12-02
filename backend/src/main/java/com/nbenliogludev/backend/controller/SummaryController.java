package com.nbenliogludev.backend.controller;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nbenliogludev.backend.entity.Note;
import com.nbenliogludev.backend.entity.Task;
import com.nbenliogludev.backend.service.NoteService;
import com.nbenliogludev.backend.service.TaskService;
import jakarta.validation.constraints.Min;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/summary")
@RequiredArgsConstructor
@Slf4j
public class SummaryController {

    private static final ZoneId ZONE = ZoneId.of("Europe/Istanbul");
    private static final DateTimeFormatter ISO_LOCAL = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final TaskService taskService;
    private final NoteService noteService;

    private final @Qualifier("openAiRestClient") RestClient openAi;
    private final ObjectMapper om = new ObjectMapper();

    @Value("${app.ai.model:gpt-4o-mini}")
    private String aiModel;

    /**
     * Daily AI Summary for a given date (default: today in Europe/Istanbul).
     * Example: GET /api/v1/summary/daily?date=2025-09-14&notesLimit=2
     */
    @GetMapping(path = "/daily", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<DailySummaryResponse> daily(
            @RequestParam(value = "date", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(value = "notesLimit", required = false, defaultValue = "2") @Min(0) int notesLimit
    ) {

        LocalDate target = (date != null) ? date : LocalDate.now(ZONE);
        LocalDateTime dayStart = target.atStartOfDay();
        LocalDateTime dayEnd = target.plusDays(1).atStartOfDay();

        // Tasks in day window
        List<Task> tasks = taskService.listBetween(dayStart, dayEnd);

        // Metrics
        int tasksPlanned = tasks.size();
        int tasksDone = countDone(tasks, dayEnd);
        double focusHours = calcFocusHours(tasks, dayStart, dayEnd);
        int deadlines = countDeadlines(tasks, dayStart, dayEnd);

        int reign = tasksPlanned == 0 ? 0 : clamp((int) Math.round((tasksDone * 100.0) / tasksPlanned), 0, 100);
        int productivity = calcProductivityScore(tasksDone, tasksPlanned, focusHours); // 0..10

        // Yesterday’s tasks to feed AI for “victory”
        LocalDateTime yStart = target.minusDays(1).atStartOfDay();
        LocalDateTime yEnd = target.atStartOfDay();
        List<Task> yesterdayTasks = taskService.listBetween(yStart, yEnd);

        // Recent notes: last 7 days, pick latest N by createdAt
        List<Note> recentNotesPool = noteService.listByDate(target.minusDays(7), target.plusDays(1));
        List<NoteItem> recentNotes = recentNotesPool.stream()
                .sorted(Comparator.comparing(Note::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())).reversed())
                .limit(Math.max(0, notesLimit))
                .map(NoteItem::from)
                .toList();

        // Ask AI to draft victory/focus/recommendations (Turkish), fallback heuristics if fails
        AiNarrative nar = generateNarrative(target, tasks, yesterdayTasks, tasksDone, tasksPlanned, focusHours, deadlines);

        DailySummaryResponse resp = new DailySummaryResponse();
        resp.setDate(target.toString());
        resp.setReignPercent(reign);
        resp.setProductivityScore(productivity);
        resp.setTasksDone(tasksDone);
        resp.setFocusTimeHours(round1(focusHours));
        resp.setDeadlines(deadlines);
        resp.setYesterdaysVictory(nar.victory());
        resp.setTodaysFocus(nar.todaysFocus());
        resp.setAiRecommendations(nar.recommendations());
        resp.setRecentNotes(recentNotes);

        return ResponseEntity.ok(resp);
    }

    /* ----------------------- Calculations ----------------------- */

    private int countDone(List<Task> tasks, LocalDateTime dayEnd) {
        if (tasks.isEmpty()) return 0;
        LocalDateTime now = LocalDateTime.now(ZONE);
        boolean isPastDay = dayEnd.isBefore(now);
        return (int) tasks.stream().filter(t -> {
            LocalDateTime end = t.getEndDate();
            if (end == null) return false;
            // On the target day: consider done if end <= min(now, dayEnd).
            LocalDateTime threshold = isPastDay ? dayEnd : now;
            return !end.isAfter(threshold);
        }).count();
    }

    private double calcFocusHours(List<Task> tasks, LocalDateTime dayStart, LocalDateTime dayEnd) {
        long seconds = 0L;
        for (Task t : tasks) {
            LocalDateTime s = t.getStartDate();
            LocalDateTime e = t.getEndDate();
            if (s == null || e == null) continue;
            LocalDateTime start = s.isBefore(dayStart) ? dayStart : s;
            LocalDateTime end = e.isAfter(dayEnd) ? dayEnd : e;
            if (end.isAfter(start)) {
                seconds += Duration.between(start, end).getSeconds();
            }
        }
        return seconds / 3600.0;
    }

    private int countDeadlines(List<Task> tasks, LocalDateTime dayStart, LocalDateTime dayEnd) {
        return (int) tasks.stream()
                .filter(t -> t.getEndDate() != null &&
                        !t.getEndDate().isBefore(dayStart) &&
                        t.getEndDate().isBefore(dayEnd))
                .count();
    }

    private int calcProductivityScore(int done, int planned, double focusHours) {
        // Simple, explainable 0..10 score
        double doneRatio = planned == 0 ? 0.0 : (double) done / planned;       // 0..1
        double focusRatio = Math.min(focusHours / 6.0, 1.0);                   // 0..1 (6h focus ~ max)
        double score = 0.65 * doneRatio + 0.35 * focusRatio;                   // weights
        return clamp((int) Math.round(score * 10.0), 0, 10);
    }

    private int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }
    private double round1(double v) { return Math.round(v * 10.0) / 10.0; }

    /* ----------------------- AI Narrative ----------------------- */

    private AiNarrative generateNarrative(LocalDate date,
                                          List<Task> dayTasks,
                                          List<Task> yesterdayTasks,
                                          int tasksDone,
                                          int tasksPlanned,
                                          double focusHours,
                                          int deadlines) {

        // Compact data for AI
        List<Map<String, Object>> today = dayTasks.stream().map(this::taskToMap).toList();
        List<Map<String, Object>> yesterday = yesterdayTasks.stream().map(this::taskToMap).toList();

        Map<String, Object> payload = new HashMap<>();
        payload.put("model", aiModel);
        payload.put("temperature", 0.3);

        String system = """
            Türkçe kısa içerik üret. Aşağıdaki formatta KESİN JSON döndür.
            Amaç:
            - Dün için motive edici tek cümlelik bir "zafer" özeti (victory).
            - Bugün için tek cümlelik "odak" başlığı (todaysFocus).
            - 2–3 maddelik kısa, uygulanabilir öneri (recommendations) — madde imleri olmadan yalın metin dizisi.

            Kısıtlar:
            - Aşırı süslü dil kullanma.
            - 220 karakteri aşma (tek cümlelik alanlar).
            - Öneriler net ve uygulanabilir olsun (ör. toplu iş, zaman bloklama, önceliklendirme, molalar).

            ÇIKTI ŞEMASI (strict):
            {"victory":"...", "todaysFocus":"...", "recommendations":["...", "..."]}
            """;

        Map<String, Object> user = new LinkedHashMap<>();
        user.put("timezone", "Europe/Istanbul");
        user.put("date", date.toString());
        user.put("today", today);
        user.put("yesterday", yesterday);
        user.put("metrics", Map.of(
                "tasksDone", tasksDone,
                "tasksPlanned", tasksPlanned,
                "focusHours", round1(focusHours),
                "deadlines", deadlines
        ));

        List<Map<String, String>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", toJson(user)));
        payload.put("messages", messages);

        Map<String, Object> schema = Map.of(
                "type", "object",
                "additionalProperties", false,
                "properties", Map.of(
                        "victory", Map.of("type", "string"),
                        "todaysFocus", Map.of("type", "string"),
                        "recommendations", Map.of("type", "array", "items", Map.of("type", "string"), "minItems", 2, "maxItems", 4)
                ),
                "required", List.of("victory", "todaysFocus", "recommendations")
        );
        payload.put("response_format", Map.of(
                "type", "json_schema",
                "json_schema", Map.of("name", "daily_summary_narrative", "schema", schema, "strict", true)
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
            if (!StringUtils.hasText(content)) return heuristicNarrative(date, tasksDone, tasksPlanned, focusHours);

            JsonNode out = om.readTree(content);
            String victory = out.path("victory").asText(null);
            String focus = out.path("todaysFocus").asText(null);
            List<String> recs = new ArrayList<>();
            JsonNode arr = out.path("recommendations");
            if (arr.isArray()) arr.forEach(n -> { if (n.isTextual()) recs.add(n.asText()); });

            if (!StringUtils.hasText(victory) || !StringUtils.hasText(focus) || recs.isEmpty()) {
                return heuristicNarrative(date, tasksDone, tasksPlanned, focusHours);
            }
            return new AiNarrative(victory.trim(), focus.trim(), recs);
        } catch (RestClientResponseException e) {
            log.warn("AI narrative failed: status={} body={}", e.getRawStatusCode(), e.getResponseBodyAsString());
            return heuristicNarrative(date, tasksDone, tasksPlanned, focusHours);
        } catch (Exception e) {
            log.error("AI narrative error", e);
            return heuristicNarrative(date, tasksDone, tasksPlanned, focusHours);
        }
    }

    private AiNarrative heuristicNarrative(LocalDate date, int done, int planned, double focusHours) {
        String victory = "Dün güçlü bir ilerleme sağladınız—ivmeyi koruyun.";
        String focus = "Bugün: en kritik 1–2 işi önce bitirin, 90 dk odak blokları planlayın.";
        List<String> recs = List.of(
                "Benzer işleri topluca planlayın ve 60–90 dk odak blokları oluşturun",
                "Her bloktan sonra 5–10 dk kısa mola verin",
                "Günün en zor işini sabah ilk blokta yapın"
        );
        // Slightly adapt if zero planned
        if (planned == 0) {
            focus = "Bugün: öncelik listesi çıkarın ve 2 odak bloğu ayırın.";
        }
        if (focusHours >= 5.0) {
            recs = List.of(
                    "Enerjiyi korumak için öğleden sonra 15–20 dk yürüyüş molası verin",
                    "Gün sonunda hızlı bir sonuç özeti yazın",
                    "Yarın için 3 öncelik belirleyin"
            );
        }
        return new AiNarrative(victory, focus, recs);
    }

    /* ----------------------- Helpers ----------------------- */

    private Map<String, Object> taskToMap(Task t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("description", t.getDescription());
        m.put("startIso", t.getStartDate() == null ? null : t.getStartDate().format(ISO_LOCAL));
        m.put("endIso", t.getEndDate() == null ? null : t.getEndDate().format(ISO_LOCAL));
        return m;
    }

    private String toJson(Object o) {
        try { return om.writeValueAsString(o); }
        catch (Exception e) { return "{}"; }
    }

    /* ----------------------- DTOs ----------------------- */

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DailySummaryResponse {
        // Stats
        private String date;               // yyyy-MM-dd
        private Integer reignPercent;      // e.g., 85
        private Integer productivityScore; // 0..10
        private Integer tasksDone;         // count
        private Double  focusTimeHours;    // e.g., 4.5
        private Integer deadlines;         // count

        // Narrative
        private String yesterdaysVictory;  // short line
        private String todaysFocus;        // short line
        private List<String> aiRecommendations;

        // Notes
        private List<NoteItem> recentNotes;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class NoteItem {
        private Long id;
        private String content;
        private LocalDateTime createdAt;
        private LocalDateTime updatedAt;

        public static NoteItem from(Note n) {
            NoteItem i = new NoteItem();
            i.id = n.getId();
            i.content = n.getContent();
            i.createdAt = n.getCreatedAt();
            i.updatedAt = n.getUpdatedAt();
            return i;
        }
    }

    private record AiNarrative(String victory, String todaysFocus, List<String> recommendations) {}
}
