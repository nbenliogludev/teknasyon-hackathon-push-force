package com.nbenliogludev.backend.service.impl;

import com.nbenliogludev.backend.dto.request.LoginRequest;
import com.nbenliogludev.backend.dto.response.AuthResponse;
import com.nbenliogludev.backend.entity.User;
import com.nbenliogludev.backend.enums.Role;
import com.nbenliogludev.backend.prompt.Prompts;
import com.nbenliogludev.backend.repository.UserRepository;
import com.nbenliogludev.backend.security.JwtUtils;
import com.nbenliogludev.backend.service.AuthService;
import com.nbenliogludev.backend.service.ImageGenerateService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthServiceImpl implements AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtils jwtUtils;
    private final ImageGenerateService imageGenerateService;

    @Value("${app.media.dir}")
    private String mediaDirProp;

    @Override
    public AuthResponse registerWithPhoto(String nickname, String email, String password, MultipartFile photo) throws IOException {
        if (photo == null || photo.isEmpty())
            throw new IllegalArgumentException("Photo is required");
        if (userRepository.existsByEmail(email))
            throw new IllegalArgumentException("Email already in use");

        User user = new User();
        user.setNickname(nickname);
        user.setEmail(email);
        user.setPassword(passwordEncoder.encode(password));
        user.setRole(Role.USER);
        user.setEnabled(true);

        String prompt = Prompts.GOT_IMAGE_FROM_PHOTO.getRawTemplate();
        String avatarPath = imageGenerateService.generateImageFromPhoto(photo.getBytes(), photo.getContentType(), prompt);

        user.setAvatarPhoto(normalizeAvatarPath(avatarPath));
        userRepository.save(user);

        return buildAuthResponse(user);
    }

    @Override
    public AuthResponse login(LoginRequest request) {
        User user = userRepository.findByEmail(request.getEmail())
                .orElseThrow(() -> new IllegalArgumentException("Invalid credentials"));
        return buildAuthResponse(user);
    }

    private AuthResponse buildAuthResponse(User user) {
        String access = jwtUtils.generateToken(user.getEmail());
        String avatarUrl = normalizeAvatarPath(user.getAvatarPhoto());
        EncodedAvatar encoded = loadAvatarAsBase64(user.getAvatarPhoto());

        return AuthResponse.builder()
                .accessToken(access)
                .refreshToken(null)
                .email(user.getEmail())
                .nickname(user.getNickname())
                .avatarUrl(avatarUrl)
                .avatarBase64(encoded != null ? encoded.base64 : null)
                .avatarMimeType(encoded != null ? encoded.mimeType : null)
                .build();
    }

    private String normalizeAvatarPath(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String path = raw.replace("\\", "/");
        if (path.startsWith("http://") || path.startsWith("https://")) return path;
        int idx = path.indexOf("/media/");
        if (idx >= 0) return path.substring(idx);
        if (path.startsWith("media/")) path = path.substring("media".length());
        if (!path.startsWith("/")) path = "/" + path;
        if (!path.startsWith("/media/")) path = "/media" + path;
        return path;
    }

    private EncodedAvatar loadAvatarAsBase64(String storedPath) {
        try {
            if (storedPath == null || storedPath.isBlank()) return null;

            String p = storedPath.replace("\\", "/");

            // Do not fetch remote URLs
            if (p.startsWith("http://") || p.startsWith("https://")) {
                log.warn("Avatar is a remote URL; skipping Base64: {}", p);
                return null;
            }

            // 1) If it's a file URI, use it directly
            Path candidate = null;
            try {
                if (p.startsWith("file:")) {
                    candidate = Path.of(java.net.URI.create(p)).toAbsolutePath().normalize();
                } else if (Path.of(p).isAbsolute()) {
                    // 2) Absolute filesystem path
                    candidate = Path.of(p).toAbsolutePath().normalize();
                }
            } catch (Exception ignored) {}

            // 3) Resolve relative `/media/...` under configured media dir
            if (candidate == null || !Files.exists(candidate)) {
                String relative;
                if (p.startsWith("/media/")) relative = p.substring("/media/".length());
                else if (p.startsWith("media/")) relative = p.substring("media/".length());
                else if (p.startsWith("/")) relative = p.substring(1);
                else relative = p;

                Path mediaDir = Paths.get(mediaDirProp).toAbsolutePath().normalize();
                Path file = mediaDir.resolve(relative).normalize();

                if (Files.exists(file)) {
                    candidate = file;
                } else {
                    // 4) Fallback: try `./media` under current working dir
                    Path fallback = Paths.get(System.getProperty("user.dir"), "media", relative)
                            .toAbsolutePath().normalize();
                    if (Files.exists(fallback)) {
                        candidate = fallback;
                    } else {
                        log.warn("Avatar file not found. Tried: {}, fallback: {}, configured: {}",
                                file, fallback, mediaDir);
                        return null;
                    }
                }
            }

            log.info("Encoding avatar file: {}", candidate);

            byte[] bytes = Files.readAllBytes(candidate);
            String base64 = Base64.getEncoder().encodeToString(bytes);

            String mime = Files.probeContentType(candidate);
            if (mime == null) {
                String lower = candidate.getFileName().toString().toLowerCase();
                if (lower.endsWith(".png")) mime = "image/png";
                else if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) mime = "image/jpeg";
                else if (lower.endsWith(".gif")) mime = "image/gif";
                else if (lower.endsWith(".webp")) mime = "image/webp";
                else mime = "application/octet-stream";
            }
            return new EncodedAvatar(base64, mime);
        } catch (Exception e) {
            log.error("Failed to encode avatar as Base64", e);
            return null;
        }
    }

    private record EncodedAvatar(String base64, String mimeType) {}
}