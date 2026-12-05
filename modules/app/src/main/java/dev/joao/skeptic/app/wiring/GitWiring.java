package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.git.MainClone;
import java.nio.file.Path;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Git over Skeptic's own main clone ({@code <data-dir>/repo}, DESIGN §6.1, §9.1), never the user's netspring clone.
 * Objects, diffs and line mapping read it by SHA. Sync fetches into it.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GitWiring.GitProperties.class)
public class GitWiring {

    static final String NETSPRING_URL = "https://github.com/netspringio/netspring";

    /**
     * {@code skeptic.git.*}. Kept here until the coordinator moves it into {@code SkepticProperties}.
     *
     * @param mainClone Skeptic's main clone, {@code <data-dir>/repo} by default
     * @param githubUrl the repository the main clone fetches from
     */
    @ConfigurationProperties("skeptic.git")
    public record GitProperties(
            @Nullable Path mainClone, @Nullable String githubUrl) {}

    /** Where the main clone lives and what it fetches from, defaults applied. */
    public record MainCloneLocation(Path path, String githubUrl) {}

    @Bean
    MainCloneLocation mainCloneLocation(GitProperties git, SkepticProperties skeptic) {
        Path path =
                git.mainClone() != null ? git.mainClone() : skeptic.dataDir().resolve("repo");
        String url = git.githubUrl() != null ? git.githubUrl() : NETSPRING_URL;
        return new MainCloneLocation(path.toAbsolutePath().normalize(), url);
    }

    @Bean
    GitModule gitModule(ProcessRunner runner) {
        return new GitModule(runner);
    }

    @Bean
    GitObjects gitObjects(GitModule git, MainCloneLocation clone) {
        return git.objects(clone.path());
    }

    @Bean
    DiffSource diffSource(GitModule git, MainCloneLocation clone) {
        return git.diffs(clone.path());
    }

    @Bean
    LineMapper lineMapper(GitModule git, MainCloneLocation clone) {
        return git.lines(clone.path());
    }

    @Bean
    MainClone mainClone(GitModule git, MainCloneLocation clone) {
        return git.mainClone(clone.path(), clone.githubUrl());
    }
}
