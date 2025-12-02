package com.nbenliogludev.backend.controller;

import com.nbenliogludev.backend.dto.request.LoginRequest;
import com.nbenliogludev.backend.dto.response.AuthResponse;
import com.nbenliogludev.backend.service.AuthService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * @author nbenliogludev
 */
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @PostMapping(path = "/register", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AuthResponse> registerWithPhoto(
            @RequestPart("nickname") String nickname,
            @RequestPart("email") String email,
            @RequestPart("password") String password,
            @RequestPart("photo") MultipartFile photo
    ) throws IOException {
        return ResponseEntity.ok(authService.registerWithPhoto(nickname, email, password, photo));
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok(authService.login(request));
    }

}
