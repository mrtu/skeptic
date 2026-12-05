package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.cli.GitHubCli;
import dev.joao.skeptic.cli.LinearCli;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.process.ProcessRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The one {@link ProcessRunner} every module runs processes through, and the read-only {@code gh} and
 * {@code linear} clients. Tests replace the runner with a {@code @Primary} scripted one.
 */
@Configuration(proxyBeanMethods = false)
public class CliWiring {

    @Bean
    ProcessRunner processRunner() {
        return ProcessRunners.jdk();
    }

    @Bean
    GitHubCli gitHubCli(ProcessRunner runner) {
        return new GitHubCli(runner);
    }

    @Bean
    LinearCli linearCli(ProcessRunner runner) {
        return new LinearCli(runner);
    }
}
