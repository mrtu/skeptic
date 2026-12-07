package dev.joao.skeptic.app.api;

import dev.joao.skeptic.app.security.SessionTokenFilter;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /api/session}: the session token every other state-changing request carries in
 * {@code X-Skeptic-Session} (DESIGN §13, §14.2). {@code bin/skeptic} asks for it before it enqueues or cancels.
 *
 * <p>It is the one POST that needs no token. {@code LoopbackOnlyFilter} still applies, so only a process on this
 * machine, or a page served by Skeptic itself, gets an answer: a cross-site page is refused on its {@code Origin} or
 * {@code Sec-Fetch-Site}, and a rebinding page on its {@code Host}. Any local process can already read the token
 * from {@code index.html}.
 *
 * <p>The token lives as long as the app. {@code expiresAt} is when a client should ask again, at most 24 hours on.
 */
@RestController
public class SessionController {

    /** A client asks for the token again after this long. */
    static final Duration REFRESH_AFTER = Duration.ofHours(24);

    private final Clock clock;

    public SessionController(Clock clock) {
        this.clock = clock;
    }

    /** The contract's session response. */
    public record Session(String token, Instant expiresAt) {}

    @PostMapping(path = SessionTokenFilter.SESSION_PATH, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Session> create() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new Session(
                        SessionTokenFilter.getSessionToken(), clock.instant().plus(REFRESH_AFTER)));
    }
}
