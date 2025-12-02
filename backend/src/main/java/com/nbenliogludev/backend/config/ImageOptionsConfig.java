package com.nbenliogludev.backend.config;

import org.springframework.ai.image.ImageOptions;
import org.springframework.ai.openai.OpenAiImageOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * @author nbenliogludev
 */
@Configuration
public class ImageOptionsConfig {

    @Value("${app.image.model:gpt-image-1}")
    private String model;

    @Value("${app.image.size:1024x1024}")
    private String size;

    @Value("${app.image.n:1}")
    private Integer n;

    @Value("${app.image.response-format:url}")
    private String responseFormat;

    @Value("${app.image.style:natural}")
    private String style;

    @Value("${app.image.quality:standard}")
    private String quality;

    @Bean
    public ImageOptions defaultImageOptions() {
        int[] wh = parseSize(size);
        return OpenAiImageOptions.builder()
                .model(model)
                .N(n)
                .width(wh[0])
                .height(wh[1])
                .responseFormat(responseFormat)
                .style(style)
                .quality(quality)
                .build();
    }

    private static int[] parseSize(String s) {
        String[] p = s.toLowerCase().split("x");
        int w = Integer.parseInt(p[0].trim());
        int h = (p.length > 1) ? Integer.parseInt(p[1].trim()) : w;
        return new int[] { w, h };
    }
}