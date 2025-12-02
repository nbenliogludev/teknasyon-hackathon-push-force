package com.nbenliogludev.backend.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nbenliogludev.backend.prompt.Prompts;
import com.nbenliogludev.backend.service.PromptImproveService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI Chat Completions tabanlı prompt iyileştirme servisi.
 * - Sistem iletisi: Prompts.IMPROVE_PROMPT_SYSTEM (TR yönergeli)
 * - Kullanıcı girdisi hangi dilde ise o dilde, sadece düzeltilmiş metni döndürür.
 */
@Service
@Slf4j
public class PromptImproveServiceImpl implements PromptImproveService {

    private final RestClient openAi;
    private final ObjectMapper om = new ObjectMapper();

    @Value("${app.ai.model:gpt-4o-mini}")
    private String model;

    public PromptImproveServiceImpl(@Qualifier("openAiRestClient") RestClient openAiRestClient) {
        this.openAi = openAiRestClient;
    }

    @Override
    public String improve(String prompt) {
        if (!StringUtils.hasText(prompt)) return "";

        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("model", model);
            payload.put("temperature", 0.2);

            String system = Prompts.IMPROVE_PROMPT_SYSTEM.render(Map.of());

            // Chat formatı
            List<Map<String, String>> messages = List.of(
                    Map.of("role", "system", "content", system),
                    Map.of("role", "user", "content", prompt)
            );
            payload.put("messages", messages);

            @SuppressWarnings("unchecked")
            Map<String, Object> resp = openAi.post()
                    .uri("/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(Map.class);

            JsonNode root = om.valueToTree(resp);
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            if (!StringUtils.hasText(content)) {
                log.warn("Improve boş içerik döndü, orijinal prompt iade ediliyor.");
                return prompt;
            }
            return content.trim();

        } catch (RestClientResponseException e) {
            log.warn("OpenAI improve çağrısı başarısız: status={} body={}", e.getRawStatusCode(), e.getResponseBodyAsString());
            return prompt; // güvenli fallback
        } catch (Exception e) {
            log.error("Improve esnasında beklenmeyen hata", e);
            return prompt; // güvenli fallback
        }
    }
}
