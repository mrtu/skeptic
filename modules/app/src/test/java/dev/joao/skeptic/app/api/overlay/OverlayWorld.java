package dev.joao.skeptic.app.api.overlay;

import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.overlay.OverlayModule;
import dev.joao.skeptic.overlay.propose.CheckoutHead;
import dev.joao.skeptic.overlay.propose.ProposalSources;
import dev.joao.skeptic.overlay.propose.Proposals;
import dev.joao.skeptic.overlay.read.OverlayReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;

/**
 * A synthetic overlay checkout, main clone and index for the overlay endpoints, in a temporary directory. Nothing here
 * is real overlay content, and nothing reads the real checkout.
 *
 * <p>The checkout's head is {@code overlay}. Modules: {@code svc} (scope {@code svc}, the question "how is an order
 * saved?") and {@code web} (scope {@code web}, a flow for "how is an order posted?"). The index at {@code overlay}:
 * {@code web.Api#post} (a REST entry point) calls {@code OrderService#save}, which calls {@code OrderDao#save}.
 */
final class OverlayWorld {
    static final String SERVICE_FILE = "svc/OrderService.java";
    static final String DAO_FILE = "svc/OrderDao.java";
    static final String API_FILE = "web/Api.java";

    static final String POST = "web.Api#post(svc.Order)";
    static final String SAVE = "svc.OrderService#save(svc.Order)";
    static final String DAO_SAVE = "svc.OrderDao#save(svc.Order)";

    static final String SAVED_QUESTION = "how is an order saved?";
    static final String POSTED_QUESTION = "how is an order posted?";

    final Path checkout;
    final InMemoryGit git;
    final InMemoryCodeFacts facts = new InMemoryCodeFacts();
    final MutableClock clock = new MutableClock();
    final CommitSha overlay;
    /** The checkout's head as {@link CheckoutHead} reads it: a test can point it at a commit the clone lacks. */
    final AtomicReference<Optional<CommitSha>> head = new AtomicReference<>();

    final OverlayReader reader;

    OverlayWorld(Path dir) {
        this.checkout = dir.resolve("netspring");
        Map<String, String> tree = new LinkedHashMap<>();
        tree.put(
                SERVICE_FILE, "package svc;\nclass OrderService {\n  void save(Order o) {\n    dao.save(o);\n  }\n}\n");
        tree.put(DAO_FILE, "package svc;\ninterface OrderDao {\n  void save(Order o);\n}\n");
        tree.put(API_FILE, "package web;\nclass Api {\n  void post(Order o) {\n    service.save(o);\n  }\n}\n");
        this.git = InMemoryGit.of(
                RepoSpec.builder().commit("overlay", List.of(), tree).build());
        this.overlay = git.sha("overlay");
        head.set(Optional.of(overlay));
        facts.at(overlay)
                .type("web.Api", API_FILE, 2, 6)
                .method(POST, API_FILE, 3, 5)
                .type("svc.OrderService", SERVICE_FILE, 2, 6)
                .method(SAVE, SERVICE_FILE, 3, 5)
                .iface("svc.OrderDao", DAO_FILE, 2, 4)
                .method(DAO_SAVE, DAO_FILE, 3, 3)
                .call(POST, SAVE, API_FILE, 4)
                .call(SAVE, DAO_SAVE, SERVICE_FILE, 4)
                .entryPoint(POST, EntryPointKind.REST, "POST /orders");
        String hash = overlay.hex();
        write(".ai/meta.json", "{\"scope\": {\"path\": \"\"}, \"status\": {\"sourceHash\": \"" + hash + "\"}}");
        write("svc/.ai/meta.json", """
                {"scope": {"path": "svc"}, "status": {"sourceHash": "%s"},
                 "entryPoints": {"%s": ["OrderService.java"]}}
                """.formatted(hash, SAVED_QUESTION));
        write("web/.ai/meta.json", """
                {"scope": {"path": "web"}, "status": {"sourceHash": "%s"},
                 "flows": [{"question": "%s", "steps": [{"file": "Api.java", "symbol": "post"}]}]}
                """.formatted(hash, POSTED_QUESTION));
        this.reader = new OverlayReader(checkout, git, facts, clock);
    }

    /** OVL-2's store over this world, in {@code dataSource}, already migrated. */
    Proposals proposals(DataSource dataSource) {
        CheckoutHead checkoutHead = head::get;
        ProposalSources sources = new ProposalSources(reader, checkout, git, git, facts, checkoutHead);
        return OverlayModule.proposals(dataSource, sources, clock, new UlidGenerator(clock));
    }

    private void write(String relative, String content) {
        try {
            Path file = checkout.resolve(relative);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static OverlayWorld inTemporaryDirectory() {
        try {
            return new OverlayWorld(Files.createTempDirectory("skeptic-overlay-api"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
