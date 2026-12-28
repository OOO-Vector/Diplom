package com.teamai.orchestrator.core.api;

import com.teamai.orchestrator.core.application.UserService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import com.teamai.orchestrator.infrastructure.security.AuthRateLimiter;
import com.teamai.orchestrator.infrastructure.security.AuthClientAddress;

@RestController
public class UserController {
    private final UserService users;
    private final AuthRateLimiter limits;
    private final AuthClientAddress addresses;
    public UserController(UserService users, AuthRateLimiter limits, AuthClientAddress addresses) {
        this.users = users; this.limits = limits; this.addresses = addresses;
    }

    @GetMapping("/api/v1/auth/csrf")
    public Map<String, String> csrf(CsrfToken csrf) {
        return Map.of("headerName", csrf.getHeaderName(), "token", csrf.getToken());
    }
    @PostMapping("/api/v1/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        limits.acquire("register:" + addresses.resolve(http), 5);
        limits.acquire("register-global", 30);
        return users.register(request);
    }

    @GetMapping("/api/v1/users/me")
    public UserResponse me(Authentication authentication) { return users.current(authentication.getName()); }
}
