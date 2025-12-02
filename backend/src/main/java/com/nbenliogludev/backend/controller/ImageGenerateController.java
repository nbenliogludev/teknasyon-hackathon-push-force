package com.nbenliogludev.backend.controller;

import com.nbenliogludev.backend.dto.response.RestResponse;
import com.nbenliogludev.backend.prompt.Prompts;
import com.nbenliogludev.backend.service.ImageGenerateService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/**
 * @author nbenliogludev
 */
@RestController
@RequestMapping(path = "/api/v1/images", produces = MediaType.APPLICATION_JSON_VALUE)
public class ImageGenerateController {

    private final ImageGenerateService imageGenerateService;

    public ImageGenerateController(ImageGenerateService imageGenerateService) {
        this.imageGenerateService = imageGenerateService;
    }

    @PostMapping(value = "/generateGotCharacterFromPhoto", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public RestResponse<String> generateGotCharacterFromPhoto(@RequestPart("photo") MultipartFile photo) throws IOException {
        if (photo == null || photo.isEmpty()) {
            throw new ResponseStatusException(BAD_REQUEST, "Field 'photo' is required");
        }

        String prompt = Prompts.GOT_IMAGE_FROM_PHOTO.getRawTemplate();
        String result = imageGenerateService.generateImageFromPhoto(photo.getBytes(), photo.getContentType(), prompt);
        return RestResponse.of(result);
    }

}
