package com.nbenliogludev.backend.prompt;

import java.util.Map;

/**
 * @author nbenliogludev
 */
public class PromptTemplate {

    private final String template;

    private PromptTemplate(String template) {
        this.template = template;
    }

    public static PromptTemplate of(String template) {
        return new PromptTemplate(template);
    }

    public String render(Map<String, String> params) {
        String rendered = template;
        for (Map.Entry<String, String> entry : params.entrySet()) {
            rendered = rendered.replace("{{" + entry.getKey() + "}}", entry.getValue());
        }
        return rendered;
    }

    public String getRawTemplate() {
        return template;
    }
}
