package com.nbenliogludev.backend.service;

/**
 * @author nbenliogludev
 */
public interface ImageGenerateService {
    String generateImageFromPhoto(byte[] photo, String mimeType, String prompt);
}
