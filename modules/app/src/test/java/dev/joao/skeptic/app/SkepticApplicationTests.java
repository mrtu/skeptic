package dev.joao.skeptic.app;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SkepticApplicationTests {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    MigratedSchema schema;

    @Test
    void contextStartsAndMigrates() {
        assertThat(schema.schemas()).isNotNull();
    }

    @Test
    void metaReportsNameAndFeatures() {
        assertThat(mvc.get()
                        .uri("/api/meta")
                        .header("Host", "127.0.0.1:7779")
                        .header(
                                dev.joao.skeptic.app.security.SessionTokenFilter.HEADER,
                                dev.joao.skeptic.app.security.SessionTokenFilter.getSessionToken()))
                .hasStatusOk()
                .bodyJson()
                .satisfies(json -> {
                    assertThat(json).extractingPath("$.name").isEqualTo("skeptic");
                    assertThat(json).extractingPath("$.features.example").isEqualTo(true);
                });
    }
}
