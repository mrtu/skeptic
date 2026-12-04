package dev.joao.skeptic.app.api;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * SPA fallback: serves index.html for unknown non-/api paths (DESIGN §11, finding 17 minor).
 */
@Controller
public class SpaFallbackController {

    /**
     * Catch-all for client-side routes. Excludes /api/** (REST), /mcp (MCP transport), and static resources.
     */
    @GetMapping(value = "/{path:^(?!api|mcp|static).*}/**")
    public String forward() {
        return "forward:/index.html";
    }
}
