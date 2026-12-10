package dev.joao.skeptic.app.api;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * SPA fallback: serves {@code index.html} for the client's own routes (DESIGN §11).
 *
 * <p>Only the routes the frontend defines are forwarded. A catch-all also matched {@code /index.html} and the assets,
 * and since controllers win over static resources the forward reached this controller again until the stack overflowed
 * (wave M3 review X-1). {@code /} and {@code /index.html} are Spring Boot's welcome page, and assets are static
 * resources, so a missing asset is a 404 rather than the page. A file name in a {@code /code} route is a route, not a
 * resource. {@code /dev/**} is the Monaco test page the header links on every page (wave M3b review, NC-1).
 */
@Controller
public class SpaFallbackController {

    /** The frontend's routes ({@code frontend/src/routes}), each with whatever follows. */
    @GetMapping({"/prs/**", "/jobs", "/jobs/**", "/code/**", "/dev/**"})
    public String forward() {
        return "forward:/index.html";
    }
}
