package com.nbenliogludev.backend.service;

import com.nbenliogludev.backend.dto.request.LoginRequest;
import com.nbenliogludev.backend.dto.request.RegisterRequest;
import com.nbenliogludev.backend.dto.response.AuthResponse;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * @author nbenliogludev
 */
public interface AuthService {
    
    /**
     * Register a new user
     * 
     * @param request the registration request
     * @return authentication response with token
     */
//    AuthResponse register(RegisterRequest request);
    AuthResponse registerWithPhoto(String nickname, String email, String password, MultipartFile photo) throws IOException;
    /**
     * Authenticate a user
     * 
     * @param request the login request
     * @return authentication response with token
     */
    AuthResponse login(LoginRequest request);

}
