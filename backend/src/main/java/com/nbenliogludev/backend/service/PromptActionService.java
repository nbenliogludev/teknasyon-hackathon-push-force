package com.nbenliogludev.backend.service;

public interface PromptActionService {

    enum Action {
        CREATE_TASK, CREATE_NOTE, LIST_TASKS,
        LIST_NOTES_BY_DATE, GET_NOTES_BY_CONTENT,
        CHAT
    }

    // Extended to carry note fields as well
    record RouteResult(
            Action action,
            String taskDescription,
            String taskStartIso,
            String taskEndIso,
            String noteContent,
            String chatReply,
            String listStartIso,
            String listEndIso,
            String notesStartIso,
            String notesEndIso,
            String notesQuery
    ) {}

    RouteResult route(String prompt);
}
