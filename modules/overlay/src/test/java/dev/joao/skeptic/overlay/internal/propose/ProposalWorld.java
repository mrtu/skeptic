package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.overlay.OverlayModule;
import dev.joao.skeptic.overlay.propose.CheckoutHead;
import dev.joao.skeptic.overlay.propose.ProposalContext;
import dev.joao.skeptic.overlay.propose.ProposalLimits;
import dev.joao.skeptic.overlay.propose.ProposalSources;
import dev.joao.skeptic.overlay.propose.Proposals;
import dev.joao.skeptic.overlay.propose.Validation;
import dev.joao.skeptic.overlay.read.OverlayReader;
import dev.joao.skeptic.store.TestDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A synthetic overlay checkout, main clone and index for proposal tests. Nothing here is real overlay content.
 *
 * <p>Commits: {@code overlay} (the checkout's head), {@code base} (its child, the PR base: two comment lines added at
 * the top of {@code svc/OrderService.java}, shifting it by two, and its overlay line 7 changed), and {@code head} (the
 * PR head: base line 10 of that file changed, {@code svc/New.java} added).
 *
 * <p>Modules: {@code .} (root), {@code svc} (scope {@code svc}, an entry {@code OrderService.save} with one flag, an
 * open finding on {@code charge}, the question "how is an order saved?"), and {@code web} (scope {@code web}, a flow
 * in {@code meta.json} for "how is an order paid?" and one in {@code flows.json}).
 *
 * <p>The index at {@code overlay}: {@code web.Api#post} (REST entry point) calls {@code OrderService#save}, which calls
 * {@code OrderDao#save}, which {@code JdbcOrderDao#save} overrides. Line 4 of {@code save} also holds a lambda, which
 * a finding there counts as {@code save}'s. {@code web.Api#batch} (REST) calls the wrapper
 * {@code svc.Wrap#sync} and references {@code OrderService#save}. {@code Api#post} calls {@code OrderService#charge}
 * by name only.
 */
final class ProposalWorld implements AutoCloseable {
    static final String SERVICE_FILE = "svc/OrderService.java";
    static final String API_FILE = "web/Api.java";

    static final String POST = "web.Api#post(svc.Order)";
    static final String BATCH = "web.Api#batch(svc.Order)";
    static final String SAVE = "svc.OrderService#save(svc.Order)";
    static final String CHARGE = "svc.OrderService#charge(svc.Order)";
    static final String DAO_SAVE = "svc.OrderDao#save(svc.Order)";
    static final String JDBC_SAVE = "svc.JdbcOrderDao#save(svc.Order)";
    static final String SYNC = "svc.Wrap#sync(java.lang.Runnable)";

    static final String OVERLAY_SERVICE = """
            package svc;
            class OrderService {
              void save(Order o) {
                dao.save(o);
              }
              void charge(Order o) {
                int total = o.total();
                pay(total);
              }
            }
            """;
    static final String BASE_SERVICE = """
            // added at the base
            // so every line moves by two
            package svc;
            class OrderService {
              void save(Order o) {
                dao.save(o);
              }
              void charge(Order o) {
                long total = o.total();
                pay(total);
              }
            }
            """;

    final Path checkout;
    final InMemoryGit git;
    final InMemoryCodeFacts facts = new InMemoryCodeFacts();
    final MutableClock clock = new MutableClock();
    final AtomicReference<Optional<CommitSha>> head = new AtomicReference<>();
    final CommitSha overlay;
    final CommitSha base;
    final CommitSha prHead;
    final JobId job = JobId.of("01JD0000000000000000000000");
    final OverlayReader reader;
    private TestDatabase database;

    ProposalWorld(Path tempDir) {
        this(tempDir, true);
    }

    /** A world whose overlay commit is indexed only when {@code indexed}: {@link #index()} indexes it later. */
    ProposalWorld(Path tempDir, boolean indexed) {
        this.checkout = tempDir.resolve("checkout");
        Map<String, String> tree = new LinkedHashMap<>();
        tree.put(SERVICE_FILE, OVERLAY_SERVICE);
        tree.put("svc/OrderDao.java", "package svc;\ninterface OrderDao {\n  void save(Order o);\n}\n");
        tree.put(
                "svc/JdbcOrderDao.java",
                "package svc;\nclass JdbcOrderDao implements OrderDao {\n  public void save(Order o) {\n    sql();\n"
                        + "  }\n}\n");
        tree.put("svc/Wrap.java", "package svc;\nclass Wrap {\n  static void sync(Runnable r) { r.run(); }\n}\n");
        tree.put(
                API_FILE,
                "package web;\nclass Api {\n  void post(Order o) {\n    service.save(o);\n  }\n  void batch(Order o)"
                        + " {\n    Wrap.sync(service::save);\n  }\n}\n");
        this.git = InMemoryGit.of(RepoSpec.builder()
                .commit("overlay", java.util.List.of(), tree)
                .change("base", "overlay", Map.of(SERVICE_FILE, BASE_SERVICE))
                .change(
                        "head",
                        "base",
                        Map.of(
                                SERVICE_FILE,
                                BASE_SERVICE.replace("pay(total);", "payNow(total);"),
                                "svc/New.java",
                                "package svc;\nclass New {}\n"))
                .build());
        this.overlay = git.sha("overlay");
        this.base = git.sha("base");
        this.prHead = git.sha("head");
        head.set(Optional.of(overlay));
        if (indexed) {
            index();
        }
        writeCheckout();
        this.reader = new OverlayReader(checkout, git, facts, clock);
    }

    /** Indexes the overlay commit. */
    void index() {
        facts.at(overlay)
                .type("web.Api", API_FILE, 2, 9)
                .method(POST, API_FILE, 3, 5)
                .method(BATCH, API_FILE, 6, 8)
                .type("svc.OrderService", SERVICE_FILE, 2, 10)
                .method(SAVE, SERVICE_FILE, 3, 5)
                .symbol(dev.joao.skeptic.core.code.SymbolKind.LAMBDA, SAVE + "$lambda1", SERVICE_FILE, 4, 4)
                .method(CHARGE, SERVICE_FILE, 6, 9)
                .iface("svc.OrderDao", "svc/OrderDao.java", 2, 4)
                .method(DAO_SAVE, "svc/OrderDao.java", 3, 3)
                .type("svc.JdbcOrderDao", "svc/JdbcOrderDao.java", 2, 6)
                .method(JDBC_SAVE, "svc/JdbcOrderDao.java", 3, 5)
                .type("svc.Wrap", "svc/Wrap.java", 2, 4)
                .method(SYNC, "svc/Wrap.java", 3, 3)
                .call(POST, SAVE, API_FILE, 4)
                .call(SAVE, DAO_SAVE, SERVICE_FILE, 4)
                .override(JDBC_SAVE, DAO_SAVE)
                .call(BATCH, SYNC, API_FILE, 7)
                .methodRef(BATCH, SAVE, API_FILE, 7)
                .reference(new ReferenceFact(
                        SymbolId.of(POST),
                        SymbolId.of(CHARGE),
                        ReferenceKind.CALL,
                        RepoPath.of(API_FILE),
                        4,
                        1,
                        4,
                        5,
                        Confidence.NAME))
                .entryPoint(POST, EntryPointKind.REST, "POST /orders")
                .entryPoint(BATCH, EntryPointKind.REST, "POST /orders/batch");
    }

    private void writeCheckout() {
        String hash = overlay.hex();
        write(".ai/meta.json", """
                {"scope": {"path": ""}, "status": {"sourceHash": "%s"}}
                """.formatted(hash));
        write("svc/.ai/meta.json", """
                {"scope": {"path": "svc"}, "status": {"sourceHash": "%s", "lastReviewedAt": "2026-12-01T00:00:00Z"},
                 "entryPoints": {"how is an order saved?": ["OrderService.java"]}}
                """.formatted(hash));
        write("svc/.ai/index.json", """
                {"scopePath": "svc", "symbols": [
                  {"name": "OrderService.save", "kind": "method", "file": "OrderService.java",
                   "contract": "Saves the order through the DAO.", "logic": "Delegates.",
                   "flags": [{"note": "Skips validation, OrderService.java:4", "at": "2026-12-01T00:00:00Z"}]},
                  {"name": "JdbcOrderDao.save", "kind": "method", "file": "JdbcOrderDao.java",
                   "contract": "Writes the order."}
                ]}
                """);
        write("svc/.ai/findings.json", """
                {"findings": [{"id": "F-abc123", "status": "reported", "kind": "bug", "severity": "medium",
                  "summary": "Charges without a lock.", "sourceHash": "%s", "evidence": ["OrderService.java:8"]}]}
                """.formatted(hash));
        write("web/.ai/meta.json", """
                {"scope": {"path": "web"}, "status": {"sourceHash": "%s"},
                 "flows": [{"question": "how is an order paid?", "steps": [{"file": "Api.java", "symbol": "post"}]}]}
                """.formatted(hash));
        write("web/.ai/flows.json", """
                {"version": "1", "scopePath": "web", "flows": [
                  {"id": "FL-000000000000", "name": "Batch", "question": "how is a batch posted?"}]}
                """);
    }

    void write(String relative, String content) {
        try {
            Path file = checkout.resolve(relative);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    ProposalSources sources() {
        return sources(ProposalLimits.DEFAULT);
    }

    ProposalSources sources(ProposalLimits limits) {
        CheckoutHead checkoutHead = () -> head.get();
        return new ProposalSources(reader, checkout, git, git, facts, checkoutHead, limits);
    }

    ProposalContext context() {
        return new ProposalContext(Optional.of(job), PrNumber.of(7), base, prHead);
    }

    ProposalContext userContext() {
        return new ProposalContext(Optional.empty(), PrNumber.of(7), base, prHead);
    }

    Validation validate(ProposalKind kind, String module, String payload) {
        return new ProposalValidator(sources()).validate(context(), kind, module, payload, false);
    }

    Validation validate(ProposalKind kind, String module, String payload, boolean replace) {
        return new ProposalValidator(sources()).validate(context(), kind, module, payload, replace);
    }

    OverlayProposal proposal(ProposalKind kind, String module, String payload) {
        return new OverlayProposal(Optional.of(job), kind, module, payload);
    }

    Proposals proposals() {
        return proposals(ProposalLimits.DEFAULT);
    }

    /** The test database, created on first use and shared by every store of the world. */
    javax.sql.DataSource dataSource() {
        if (database == null) {
            database = TestDatabase.create(OverlayModule.SCHEMA);
        }
        return database.dataSource();
    }

    Proposals proposals(ProposalLimits limits) {
        return new SqliteProposals(
                dataSource(), new ProposalValidator(sources(limits)), limits, clock, new UlidGenerator(clock));
    }

    @Override
    public void close() {
        if (database != null) {
            database.close();
        }
    }
}
