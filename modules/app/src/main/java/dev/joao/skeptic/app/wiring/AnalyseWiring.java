package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.analyse.facts.FactsBuilder;
import dev.joao.skeptic.core.finding.FindingQuery;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The facts builder sync runs at its {@code facts} stage: every tier 1 provider (DESIGN §6.7). */
@Configuration(proxyBeanMethods = false)
public class AnalyseWiring {

    @Bean
    FactsBuilder factsBuilder(FindingQuery findings, Clock clock) {
        return FactsBuilder.tier1(findings, clock);
    }
}
