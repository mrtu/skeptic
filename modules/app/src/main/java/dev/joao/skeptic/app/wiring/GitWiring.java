package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.LineMapper;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.git.GitModule;
import dev.joao.skeptic.git.MainClone;
import java.nio.file.Path;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Git over Skeptic's own main clone ({@code <data-dir>/repo}, DESIGN §6.1, §9.1), never the user's netspring clone.
 * Objects, diffs and line mapping read it by SHA. Sync fetches into it.
 */
@Configuration(proxyBeanMethods = false)
public class GitWiring {

    /** Where the main clone lives and what it fetches from: {@code skeptic.git.*}, defaults applied. */
    public record MainCloneLocation(Path path, String githubUrl) {}

    @Bean
    MainCloneLocation mainCloneLocation(SkepticProperties skeptic) {
        return new MainCloneLocation(
                skeptic.git().mainClonePath(), skeptic.git().url());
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
