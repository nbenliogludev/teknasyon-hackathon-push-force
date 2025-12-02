package com.nbenliogludev.backend.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nbenliogludev.backend.prompt.Prompts;
import com.nbenliogludev.backend.service.PromptActionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Router service (TR). Produces structured actions for controller.
 *
 * !!! IMPORTANT !!!
 * To enable the two new note-related capabilities, extend the enum in PromptActionService:
 *
 *   enum Action {
 *       CREATE_TASK, CREATE_NOTE, LIST_TASKS, CHAT,
 *       LIST_NOTES_BY_DATE, GET_NOTES_BY_CONTENT
 *   }
 *
 * Also, update Prompts.ROUTE_ACTION_SYSTEM to document these actions for the model.
 */

@Service
@Slf4j
public class PromptActionServiceImpl implements PromptActionService {

    private static final ZoneId ZONE = ZoneId.of("Europe/Istanbul");
    private final RestClient openAi;
    private final ObjectMapper om = new ObjectMapper();

    @Value("${app.ai.model:gpt-4o-mini}")
    private String model;

    public PromptActionServiceImpl(@Qualifier("openAiRestClient") RestClient openAiRestClient) {
        this.openAi = openAiRestClient;
    }

    @Override
    public RouteResult route(String prompt) {
        if (!StringUtils.hasText(prompt)) {
            return new RouteResult(Action.CHAT, null, null, null, null,
                    "Lütfen bir metin giriniz.", null, null, null, null, null);
        }

        try {
            String nowIso = OffsetDateTime.now(ZONE).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);

            Map<String, Object> payload = new HashMap<>();
            payload.put("model", model);
            payload.put("temperature", 0.2);

            String system = Prompts.ROUTE_ACTION_SYSTEM.render(Map.of("timezone", "Europe/Istanbul", "nowIso", nowIso));
            List<Map<String, String>> messages = List.of(
                    Map.of("role", "system", "content", system),
                    Map.of("role", "user", "content", prompt)
            );
            payload.put("messages", messages);

            // Strict schema: all properties must be required; nullable => union
            Map<String, Object> S_OR_N = Map.of("type", List.of("string", "null"));
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("action", Map.of("type", "string", "enum", List.of(
                    "CREATE_TASK","CREATE_NOTE","LIST_TASKS","LIST_NOTES_BY_DATE","GET_NOTES_BY_CONTENT","CHAT"
            )));
            properties.put("taskDescription", S_OR_N);
            properties.put("taskStartIso",   S_OR_N);
            properties.put("taskEndIso",     S_OR_N);
            properties.put("noteContent",    S_OR_N);
            properties.put("chatReply",      S_OR_N);
            properties.put("listStartIso",   S_OR_N);
            properties.put("listEndIso",     S_OR_N);
            properties.put("notesStartIso",  S_OR_N);
            properties.put("notesEndIso",    S_OR_N);
            properties.put("notesQuery",     S_OR_N);

            List<String> required = List.of(
                    "action","taskDescription","taskStartIso","taskEndIso",
                    "noteContent","chatReply","listStartIso","listEndIso",
                    "notesStartIso","notesEndIso","notesQuery"
            );

            Map<String, Object> schema = Map.of(
                    "type","object","additionalProperties",false,
                    "properties",properties,"required",required
            );
            payload.put("response_format", Map.of(
                    "type","json_schema",
                    "json_schema", Map.of("name","route_response","schema",schema,"strict",true)
            ));

            @SuppressWarnings("unchecked")
            Map<String, Object> resp = openAi.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload).retrieve().body(Map.class);

            JsonNode root = om.valueToTree(resp);
            String content = root.path("choices").path(0).path("message").path("content").asText(null);
            if (!StringUtils.hasText(content)) {
                log.warn("Boş içerik döndü, heuristik fallback kullanılacak.");
                return heuristicFallback(prompt);
            }

            JsonNode out = om.readTree(content);
            Action action = toAction(out.path("action").asText("CHAT"));

            String taskDesc   = txt(out,"taskDescription");
            String taskStart  = txt(out,"taskStartIso");
            String taskEnd    = txt(out,"taskEndIso");
            String note       = txt(out,"noteContent");
            String reply      = txt(out,"chatReply");
            String listStart  = txt(out,"listStartIso");
            String listEnd    = txt(out,"listEndIso");
            String notesStart = txt(out,"notesStartIso");
            String notesEnd   = txt(out,"notesEndIso");
            String notesQuery = txt(out,"notesQuery");

            switch (action) {
                case CREATE_TASK -> {
                    LocalDateTime s = parseLocal(taskStart);
                    LocalDateTime e = parseLocal(taskEnd);
                    if (s == null || e == null || !e.isAfter(s)) {
                        s = LocalDateTime.now(ZONE);
                        e = s.plus(estimateDuration(taskDesc));
                    }
                    taskStart = s.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
                    taskEnd   = e.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
                }
                case LIST_TASKS -> {
                    LocalDateTime s = parseLocal(listStart);
                    LocalDateTime e = parseLocal(listEnd);
                    if (s == null || e == null || !e.isAfter(s)) {
                        LocalDate today = LocalDate.now(ZONE);
                        s = today.atStartOfDay();
                        e = today.plusDays(1).atStartOfDay();
                    }
                    listStart = s.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
                    listEnd   = e.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
                }
                case LIST_NOTES_BY_DATE -> {
                    LocalDateTime s = parseLocal(notesStart);
                    LocalDateTime e = parseLocal(notesEnd);
                    if (s == null || e == null || !e.isAfter(s)) {
                        LocalDate today = LocalDate.now(ZONE);
                        s = today.atStartOfDay();
                        e = today.plusDays(1).atStartOfDay();
                    }
                    notesStart = s.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
                    notesEnd   = e.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
                }
                case GET_NOTES_BY_CONTENT -> {
                    if (notesQuery != null) {
                        notesQuery = notesQuery.trim();
                        if (notesQuery.isEmpty()) notesQuery = null;
                    }
                    if (notesQuery == null) {
                        String q = extractQuoted(prompt);
                        notesQuery = StringUtils.hasText(q) ? q : null;
                    }
                }
                default -> {}
            }

            return new RouteResult(action, taskDesc, taskStart, taskEnd, note, reply,
                    listStart, listEnd, notesStart, notesEnd, notesQuery);

        } catch (RestClientResponseException e) {
            log.warn("OpenAI yönlendirme çağrısı başarısız: status={} body={}", e.getRawStatusCode(), e.getResponseBodyAsString());
            return heuristicFallback(prompt);
        } catch (Exception e) {
            log.error("OpenAI router hatası", e);
            return heuristicFallback(prompt);
        }
    }

    /* ---- helpers ---- */
    private static Action toAction(String s){ try { return Action.valueOf(s);} catch(Exception e){ return Action.CHAT; } }
    private static String txt(JsonNode n,String f){ JsonNode v=n.get(f); if(v==null||v.isNull()) return null; String t=v.asText(); return StringUtils.hasText(t)?t:null; }
    private static LocalDateTime parseLocal(String iso){ if(!StringUtils.hasText(iso)) return null; try{ return LocalDateTime.parse(iso);}catch(Exception e){return null;} }

    private static Duration estimateDuration(String description){
        String d = description==null?"":description.toLowerCase(Locale.ROOT);
        Matcher m = Pattern.compile("(\\d{1,2})\\s*(saat|sa|h|hr|hrs|hour|hours)").matcher(d);
        if(m.find()) return Duration.ofHours(Integer.parseInt(m.group(1)));
        m = Pattern.compile("(\\d{1,3})\\s*(dk|dak|dakika|min|mins|minute|minutes)").matcher(d);
        if(m.find()) return Duration.ofMinutes(Integer.parseInt(m.group(1)));
        if (d.contains("yarım saat") || d.contains("30 dk") || d.contains("30 dakika") || d.contains("half an hour")) return Duration.ofMinutes(30);
        if (d.contains("ara") || d.contains("telefon") || d.contains("call") || d.contains("görüşme")) return Duration.ofMinutes(30);
        return Duration.ofHours(1);
    }
    private static String extractQuoted(String s){
        if(!StringUtils.hasText(s)) return null;
        Matcher m = Pattern.compile("[\"“”‘’']([^\"“”‘’']{2,})[\"“”‘’']").matcher(s);
        return m.find()?m.group(1).trim():null;
    }

    /** Heuristics now return proper NOTE actions */
    private RouteResult heuristicFallback(String prompt){
        String p = prompt==null? "": prompt.toLowerCase(Locale.ROOT);

        // Notes by date
        if (p.matches(".*\\b(notlar(ı|i)?|notlarım)\\s*(listele|göster).*") ||
                p.matches(".*(notlar).*(bugün|yarın|dün|hafta).*")) {
            LocalDate today = LocalDate.now(ZONE);
            LocalDateTime s = today.atStartOfDay();
            LocalDateTime e = today.plusDays(1).atStartOfDay();
            return new RouteResult(Action.LIST_NOTES_BY_DATE, null, null, null, null, null,
                    null, null, s.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME), e.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME), null);
        }

        // Notes search
        if (p.matches(".*(notlarda|notlar(ım)?da|notlar içinde).*(ara|bul|search).*")) {
            String q = extractQuoted(prompt);
            return new RouteResult(Action.GET_NOTES_BY_CONTENT, null, null, null, null, null,
                    null, null, null, null, StringUtils.hasText(q)? q : null);
        }

        // Tasks list
        if (p.matches(".*(görev(ler)?(im)?|to-?do|yapılacaklar).*(bugün|yarın|dün|hafta).*") ||
                p.matches(".*görev(ler)?(imi)?\\s*(listele|göster).*")) {
            LocalDate today = LocalDate.now(ZONE);
            LocalDateTime s = today.atStartOfDay();
            LocalDateTime e = today.plusDays(1).atStartOfDay();
            return new RouteResult(Action.LIST_TASKS, null, null, null, null, null,
                    s.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME), e.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME), null, null, null);
        }

        // Create task
        if (p.matches(".*(hatırlat|görev|yapılacak|to-?do|son tarih|deadline|planla|takvime ekle|görev\\s*(ekle|oluştur)).*")) {
            LocalDateTime s = LocalDateTime.now(ZONE);
            return new RouteResult(Action.CREATE_TASK, prompt, s.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME),
                    s.plusHours(1).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME), null, null, null, null, null, null, null);
        }

        // Create note
        if (p.matches(".*(\\bnot\\b|not al|kaydet|bunu hatırla|unutma).*")) {
            return new RouteResult(Action.CREATE_NOTE, null, null, null, prompt, null, null, null, null, null, null);
        }

        return new RouteResult(Action.CHAT, null, null, null, null,
                "Görev/Not oluşturabilir, notları tarihe göre listeleyebilir ya da içerik içinde arayabilirim. Ne yapmak istersin?",
                null, null, null, null, null);
    }
}


