package dev.joao.skeptic.app.api.drafts;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/**
 * Rule N2 for the review draft (UX-5): the draft is local, the user copies it or opens GitHub. No class of the draft
 * store, its generation or its endpoints runs a process, opens a connection or reaches the CLI wrappers, so none can
 * call {@code gh} or GitHub. The tests need neither (no test tag needs the network).
 */
class DraftsReachNoGitHubTest {

    private static final String[] DRAFT_PACKAGES = {
        "dev.joao.skeptic.findings.draft..",
        "dev.joao.skeptic.findings.internal.draft..",
        "dev.joao.skeptic.app.api.drafts.."
    };

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(
                    "dev.joao.skeptic.findings.draft",
                    "dev.joao.skeptic.findings.internal.draft",
                    "dev.joao.skeptic.app.api.drafts");

    @Test
    void theDraftClassesReachNoProcessNetworkOrCli() {
        noClasses()
                .that()
                .resideInAnyPackage(DRAFT_PACKAGES)
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "dev.joao.skeptic.core.process..",
                        "dev.joao.skeptic.cli..",
                        "java.net..",
                        "java.net.http..",
                        "javax.net..",
                        "org.springframework.web.client..",
                        "org.springframework.web.reactive.function.client..")
                .orShould()
                .dependOnClassesThat()
                .haveFullyQualifiedName("java.lang.ProcessBuilder")
                .orShould()
                .dependOnClassesThat()
                .haveFullyQualifiedName("java.lang.Runtime")
                .check(CLASSES);
    }

    @Test
    void theRuleSeesTheDraftClasses() {
        org.assertj.core.api.Assertions.assertThat(CLASSES.stream().map(c -> c.getName()))
                .contains(
                        DraftsController.class.getName(),
                        "dev.joao.skeptic.findings.internal.draft.SqliteReviewDrafts",
                        "dev.joao.skeptic.findings.draft.ReviewDrafts");
    }
}
