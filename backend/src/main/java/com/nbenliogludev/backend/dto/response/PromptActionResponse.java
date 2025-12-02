package com.nbenliogludev.backend.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Unified response for /prompt/act results.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PromptActionResponse {

    public enum Type {
        TASK_CREATED,
        NOTE_CREATED,
        CHAT,
        TASKS_LISTED,
        NOTES_LISTED,
        DUPLICATE_TASK,
        ROUTINE_TASK
    }

    private static final DateTimeFormatter UI_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private Type type;
    /** For CHAT, getter mirrors chat to guarantee equality in JSON. */
    private String message;

    private Long taskId;
    private Long noteId;
    private String chat;
    private List<?> tasks;

    public PromptActionResponse() {}

    /* ================== Factories ================== */

    /** TASK_CREATED (simple) */
    public static PromptActionResponse taskCreated(Long id) {
        PromptActionResponse r = new PromptActionResponse();
        r.type = Type.TASK_CREATED;
        r.taskId = id;
        r.message = "Görev oluşturuldu.";
        return r;
    }

    /** TASK_CREATED (rich human message) */
    public static PromptActionResponse taskCreated(Long id, String description, LocalDateTime start, LocalDateTime end) {
        PromptActionResponse r = new PromptActionResponse();
        r.type = Type.TASK_CREATED;
        r.taskId = id;

        StringBuilder sb = new StringBuilder();
        sb.append("Görev oluşturuldu (#").append(id == null ? "-" : id).append(")");

        boolean hasDesc = description != null && !description.isBlank();
        boolean hasStart = start != null;
        boolean hasEnd = end != null;

        if (hasDesc || hasStart || hasEnd) {
            sb.append(": ");
            if (hasDesc) sb.append(description.trim());
            if (hasStart || hasEnd) {
                if (hasDesc) sb.append(" — ");
                if (hasStart) sb.append(fmt(start));
                if (hasStart && hasEnd) sb.append(" → ");
                if (hasEnd) sb.append(fmt(end));
            }
        }

        r.message = sb.toString();
        return r;
    }

    /** NOTE_CREATED (simple) */
    public static PromptActionResponse noteCreated(Long id) {
        PromptActionResponse r = new PromptActionResponse();
        r.type = Type.NOTE_CREATED;
        r.noteId = id;
        r.message = "Not oluşturuldu.";
        return r;
    }

    /** NOTE_CREATED with custom message (kept for backwards compatibility) */
    public static PromptActionResponse noteCreated(Long id, String message) {
        PromptActionResponse r = new PromptActionResponse();
        r.type = Type.NOTE_CREATED;
        r.noteId = id;
        r.message = (message == null || message.isBlank()) ? "Not oluşturuldu." : message;
        return r;
    }

    /** NOTE_CREATED that auto-builds message from the NOTE CONTENT (preferred for your case) */
    public static PromptActionResponse noteCreatedWithContent(Long id, String content) {
        return noteCreatedWithContent(id, content, 120);
    }

    /** NOTE_CREATED that auto-builds message from content with a max preview length */
    public static PromptActionResponse noteCreatedWithContent(Long id, String content, int maxPreviewLen) {
        PromptActionResponse r = new PromptActionResponse();
        r.type = Type.NOTE_CREATED;
        r.noteId = id;
        String preview = previewQuoted(content, Math.max(10, maxPreviewLen)); // guard against too small
        r.message = "Not oluşturuldu (#" + (id == null ? "-" : id) + "): " + preview;
        return r;
    }

    /** CHAT: message MUST mirror chat */
    public static PromptActionResponse chat(String chatMessage) {
        PromptActionResponse r = new PromptActionResponse();
        r.type = Type.CHAT;
        r.chat = chatMessage;
        r.message = chatMessage; // mirror
        return r;
    }

    /** CHAT (2-arg). We ignore custom message to guarantee mirroring. */
    public static PromptActionResponse chat(String chatMessage, String ignored) {
        return chat(chatMessage);
    }

    /** TASKS_LISTED */
    public static PromptActionResponse tasksListed(List<?> tasks) {
        PromptActionResponse r = new PromptActionResponse();
        r.type = Type.TASKS_LISTED;
        r.tasks = tasks;
        r.message = "Görevler listelendi.";
        return r;
    }

    public static PromptActionResponse tasksListed(List<?> tasks, String message) {
        PromptActionResponse r = tasksListed(tasks);
        if (message != null && !message.isBlank()) r.message = message;
        return r;
    }

    /** NOTES_LISTED (reuses 'tasks' field for generic list) */
    public static PromptActionResponse notesListed(List<?> notes, String message) {
        PromptActionResponse r = new PromptActionResponse();
        r.type = Type.NOTES_LISTED;
        r.tasks = notes;
        r.message = (message == null || message.isBlank()) ? "Notlar listelendi." : message;
        return r;
    }

    /** DUPLICATE_TASK */
    public static PromptActionResponse duplicateTask(Long newTaskId, List<?> similarTasks, String message) {
        PromptActionResponse r = new PromptActionResponse();
        r.type = Type.DUPLICATE_TASK;
        r.taskId = newTaskId;
        r.tasks = similarTasks;
        r.message = (message == null || message.isBlank())
                ? "Benzer görevler bulundu. Bunları tek bir görevle birleştirip eskilerini silelim mi?"
                : message;
        return r;
    }

    /** ROUTINE_TASK */
    public static PromptActionResponse routineTask(Long newTaskId, List<?> routineTasks, String advice) {
        PromptActionResponse r = new PromptActionResponse();
        r.type = Type.ROUTINE_TASK;
        r.taskId = newTaskId;
        r.tasks = routineTasks;
        r.message = (advice == null || advice.isBlank())
                ? "Bu görevler düzenli olarak tekrarlanıyor. Haftalık/aylık bir planla optimize etmeyi düşünebilirsiniz."
                : advice;
        return r;
    }

    /* ================== Helpers ================== */

    private static String fmt(LocalDateTime dt) {
        return dt == null ? "-" : dt.format(UI_FMT);
    }

    /** Build a neat quoted preview like: “yarın 15’te sınavım var…” */
    private static String previewQuoted(String s, int maxLen) {
        if (s == null) return "“(boş not)”";
        String norm = s.trim().replaceAll("\\s+", " ");
        if (norm.isEmpty()) return "“(boş not)”";
        String cut = norm.length() > maxLen ? norm.substring(0, maxLen - 1) + "…" : norm;
        return "“" + cut + "”";
    }

    /* ================== Getters/Setters ================== */

    public Type getType() { return type; }
    public void setType(Type type) { this.type = type; }

    /**
     * Guarantee: if CHAT and chat is non-empty, return chat as message.
     * This keeps JSON in sync even if someone overwrote `message`.
     */
    public String getMessage() {
        if (this.type == Type.CHAT && this.chat != null && !this.chat.isBlank()) {
            return this.chat;
        }
        return message;
    }
    public void setMessage(String message) { this.message = message; }

    public Long getTaskId() { return taskId; }
    public void setTaskId(Long taskId) { this.taskId = taskId; }

    public Long getNoteId() { return noteId; }
    public void setNoteId(Long noteId) { this.noteId = noteId; }

    public String getChat() { return chat; }
    public void setChat(String chat) {
        this.chat = chat;
        if (this.type == Type.CHAT) this.message = chat;
    }

    public List<?> getTasks() { return tasks; }
    public void setTasks(List<?> tasks) { this.tasks = tasks; }
}
