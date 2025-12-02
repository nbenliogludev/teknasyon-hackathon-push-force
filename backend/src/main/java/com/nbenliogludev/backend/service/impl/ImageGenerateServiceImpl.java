package com.nbenliogludev.backend.service.impl;

import com.nbenliogludev.backend.service.ImageGenerateService;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;


/**
 * @author nbenliogludev
 */
@Service
public class ImageGenerateServiceImpl implements ImageGenerateService {

    private final RestClient openAi;

    @Value("${app.image.model:gpt-image-1}")
    private String model;

    @Value("${app.image.size:1024x1024}")
    private String size;

    private final Path mediaDir = Path.of("./media").toAbsolutePath().normalize();
    private final String publicBase = "/media/";

    public ImageGenerateServiceImpl(@Qualifier("openAiRestClient") RestClient openAiRestClient) {
        this.openAi = openAiRestClient;
    }

    @PostConstruct
    void ensureMediaDir() {
        try { Files.createDirectories(mediaDir); }
        catch (IOException e) { throw new RuntimeException("Cannot create media dir: " + mediaDir, e); }
    }

    @Override
    public String generateImageFromPhoto(byte[] photo, String mimeType, String prompt) {
        Assert.isTrue(photo != null && photo.length > 0, "photo is empty");
        Assert.hasText(prompt, "prompt must not be empty");

        String resolvedMime = resolveSupportedMime(mimeType, photo);
        String ext = extFromMime(resolvedMime);

        MultipartBodyBuilder mb = new MultipartBodyBuilder();
        mb.part("model", model);
        mb.part("prompt", prompt);
        mb.part("size", size);

        mb.part("image", new ByteArrayResource(photo) {
                    @Override public String getFilename() { return "photo." + ext; }
                    @Override public long contentLength() { return photo.length; }
                })
                .contentType(MediaType.parseMediaType(resolvedMime));

        Map<?, ?> resp;
        try {
            resp = openAi.post()
                    .uri("/images/edits")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(mb.build())
                    .retrieve()
                    .body(Map.class);
        } catch (HttpClientErrorException e) {
            String body = e.getResponseBodyAsString(StandardCharsets.UTF_8);
            throw new IllegalStateException("OpenAI request failed (" +
                    e.getStatusCode().value() + "): " + safeTrim(body), e);
        }

        if (resp == null || resp.get("data") == null)
            throw new IllegalStateException("Empty response from OpenAI");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) resp.get("data");
        if (data.isEmpty()) throw new IllegalStateException("No image returned");

        Map<String, Object> first = data.get(0);

        String b64 = (String) first.get("b64_json");
        if (StringUtils.hasText(b64)) {
            byte[] bytes = Base64.getDecoder().decode(b64);
            String outName = uniqueName(".png");
            Path target = mediaDir.resolve(outName);
            writeFile(target, bytes);
            return publicBase + outName;
        }

        throw new IllegalStateException("No URL or base64 found in OpenAI response");
    }

    private static String resolveSupportedMime(String mime, byte[] bytes) {
        if (mime != null) mime = mime.toLowerCase(Locale.ROOT);
        if ("image/jpg".equals(mime)) mime = "image/jpeg"; // normalize

        if (isSupported(mime)) return mime;

        if (isPng(bytes)) return "image/png";
        if (isJpeg(bytes)) return "image/jpeg";
        if (isWebp(bytes)) return "image/webp";

        throw new IllegalArgumentException("Unsupported image type. Please upload JPEG, PNG, or WEBP.");
    }

    private static boolean isSupported(String mime) {
        return "image/jpeg".equals(mime) || "image/png".equals(mime) || "image/webp".equals(mime);
    }

    private static boolean isPng(byte[] b) {
        return b.length >= 8
                && (b[0] & 0xFF) == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47
                && b[4] == 0x0D && b[5] == 0x0A && b[6] == 0x1A && b[7] == 0x0A;
    }

    private static boolean isJpeg(byte[] b) {
        return b.length >= 3
                && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF;
    }

    private static boolean isWebp(byte[] b) {
        return b.length >= 12
                && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P';
    }

    private static String extFromMime(String mime) {
        if ("image/png".equals(mime)) return "png";
        if ("image/webp".equals(mime)) return "webp";
        return "jpg";
    }

    private static String uniqueName(String extWithDot) {
        if (extWithDot == null || !extWithDot.startsWith(".")) extWithDot = ".png";
        return "img-" + Instant.now().toEpochMilli() + "-" + UUID.randomUUID() + extWithDot;
    }

    private static void writeFile(Path target, byte[] bytes) {
        try { Files.write(target, bytes); }
        catch (IOException e) { throw new RuntimeException("Failed to write image file " + target, e); }
    }

    private static String safeTrim(String s) {
        return (s == null) ? "" : s.replaceAll("\\s+", " ").trim();
    }


}