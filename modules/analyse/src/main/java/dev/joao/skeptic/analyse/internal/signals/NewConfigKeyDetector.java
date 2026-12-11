package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.Detection;
import dev.joao.skeptic.analyse.signals.IndexNeed;
import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.analyse.signals.SignalDetector;
import dev.joao.skeptic.analyse.signals.SignalKinds;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.model.RepoPath;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * {@code new-config-key}: a key of a configuration file (the rules' {@code configFiles}: properties, YAML, HOCON) set
 * on an added line, that the file at the merge-base does not have (by its path there, for a renamed file). A key
 * moved within the file is not new. Diff only.
 */
public final class NewConfigKeyDetector implements SignalDetector {
    @Override
    public String kind() {
        return SignalKinds.NEW_CONFIG_KEY;
    }

    @Override
    public IndexNeed needs() {
        return IndexNeed.NONE;
    }

    @Override
    public Detection detect(SignalContext context) {
        Notes notes = new Notes();
        Sources sources = new Sources(context.git(), notes);
        for (FileDiff file : context.diff().files()) {
            Optional<RepoPath> head = file.headPath();
            if (head.isEmpty() || !context.rules().isConfigFile(head.get()) || notes.full()) {
                continue;
            }
            HeadLines lines = HeadLines.of(file);
            if (lines.added().isEmpty()) {
                continue;
            }
            Optional<String> headText = sources.read(context.head().commit(), head.get());
            Optional<String> baseText = file.basePath().isEmpty()
                    ? Optional.of("")
                    : sources.read(context.base().commit(), file.basePath().get());
            if (headText.isEmpty() || baseText.isEmpty()) {
                notes.add("keys not compared: " + Quote.of(head.get().value()));
                continue;
            }
            String name = head.get().fileName();
            Map<String, Integer> before = ConfigKeys.of(name, baseText.get());
            for (Map.Entry<String, Integer> key :
                    ConfigKeys.of(name, headText.get()).entrySet()) {
                if (before.containsKey(key.getKey()) || !lines.isAdded(key.getValue())) {
                    continue;
                }
                notes.add(context.signal(
                        kind(),
                        Optional.empty(),
                        head,
                        OptionalInt.of(key.getValue()),
                        "new config key " + Quote.of(key.getKey())
                                + ": check its default, that every environment sets it if it must, and its docs"));
            }
        }
        return notes.detection();
    }
}
