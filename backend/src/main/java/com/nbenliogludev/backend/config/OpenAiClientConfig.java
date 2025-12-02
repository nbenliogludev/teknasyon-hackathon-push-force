package com.nbenliogludev.backend.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;

/**
 * @author nbenliogludev
 */
@Configuration
public class OpenAiClientConfig {

    @Bean("openAiRestClient")
    public RestClient openAiRestClient(
            RestClient.Builder builder,
            @Value("${openai.api.base-url:https://api.openai.com/v1}") String baseUrl,
            @Value("${spring.ai.openai.api-key}") String apiKey
    ) {
        return builder
                .baseUrl(baseUrl)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .build();
    }
}
