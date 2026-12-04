package dev.joao.skeptic.spike.s3.config;

import dev.joao.skeptic.spike.s3.auth.JobContext;
import dev.joao.skeptic.spike.s3.auth.TokenStore;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

/**
 * REST controller for token management (testing only).
 */
@RestController
@RequestMapping("/api/tokens")
public class TokenController {

    private final TokenStore tokenStore;

    public TokenController(TokenStore tokenStore) {
        this.tokenStore = tokenStore;
    }

    @PostMapping("/register")
    public Map<String, String> registerToken(@RequestParam String jobId, @RequestParam int prNumber) {
        String token = UUID.randomUUID().toString();
        tokenStore.register(token, new JobContext(jobId, prNumber));
        return Map.of("token", token, "jobId", jobId, "prNumber", String.valueOf(prNumber));
    }

    @PostMapping("/revoke")
    public Map<String, String> revokeToken(@RequestParam String token) {
        tokenStore.revoke(token);
        return Map.of("status", "revoked", "token", token);
    }

    @GetMapping("/check")
    public Map<String, Boolean> checkToken(@RequestParam String token) {
        return Map.of("valid", tokenStore.isValid(token));
    }
}
