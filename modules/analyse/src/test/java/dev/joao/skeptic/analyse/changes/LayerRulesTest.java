package dev.joao.skeptic.analyse.changes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.model.RepoPath;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class LayerRulesTest {
    private static final LayerRules RULES = LayerRules.defaults();

    private static String layer(String path) {
        return RULES.layer(RepoPath.of(path)).name();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "polymon/handlers/graphql/ExperimentHandler.java",
                "polymon/handlers/graphql/wiring/ExperimentWiring.java",
                "polymon/api/graphql/Fetchers.java",
                "polymon/schema/experiment.graphqls",
                "opal/queries/flags.graphql"
            })
    void graphql(String path) {
        assertThat(layer(path)).isEqualTo("graphql");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "polymon/handlers/rest/ExportHandler.java",
                "polymon/api/rest/Routes.java",
                "polymon/web/ExperimentController.java",
                "polymon/web/HealthResource.java"
            })
    void rest(String path) {
        assertThat(layer(path)).isEqualTo("rest");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "polymon/dao/ExperimentStore.java",
                "polymon/storage/ExperimentDao.java",
                "polymon/storage/ExperimentDAO.java",
                "polymon/storage/FlagRepository.java",
                "polymon/storage/sql/queries.sql.tmpl",
                "polymon/storage/report.sql"
            })
    void daoAndSql(String path) {
        assertThat(layer(path)).isEqualTo("dao");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "opal/migrations/V001__CreateExperimentsTable.java",
                "polymon/db/migration/V12__add_flag.sql",
                "polymon/schema/V7__backfill.java",
                "polymon/schema/V30__drop_index.sql"
            })
    void migrations(String path) {
        assertThat(layer(path)).isEqualTo("migrations");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "polymon/service/ExperimentLoader.java",
                "polymon/services/Scheduler.java",
                "polymon/experiments/ExperimentService.java",
                "polymon/experiments/ExperimentServiceImpl.java"
            })
    void services(String path) {
        assertThat(layer(path)).isEqualTo("services");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "polymon/model/Experiment.java",
                "polymon/models/Flag.java",
                "polymon/domain/Org.java",
                "polymon/entity/User.java",
                "polymon/entities/App.java"
            })
    void model(String path) {
        assertThat(layer(path)).isEqualTo("model");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "polymon/config/Settings.java",
                "polymon/app/AppConfig.java",
                "polymon/app/SecurityConfiguration.java",
                "polymon/app/application.properties",
                "deploy/values.yml",
                "deploy/values.yaml",
                "polymon/app/reference.conf",
                "pyproject.toml"
            })
    void config(String path) {
        assertThat(layer(path)).isEqualTo("config");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "BUILD",
                "polymon/BUILD",
                "polymon/BUILD.bazel",
                "tools/java_rules.bzl",
                "WORKSPACE",
                "WORKSPACE.bazel",
                "MODULE.bazel",
                ".bazelrc",
                ".bazelversion",
                "maven_install.json",
                "firewatch/package.json",
                "firewatch/yarn.lock"
            })
    void build(String path) {
        assertThat(layer(path)).isEqualTo("build");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "firewatch/src/components/ExperimentTable.tsx",
                "firewatch/src/api/client.ts",
                "firewatch/src/styles/main.css"
            })
    void frontend(String path) {
        assertThat(layer(path)).isEqualTo("frontend");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "polymon/test/ExperimentFixtures.java",
                "polymon/tests/ExperimentServiceTest.java",
                "polymon/handlers/graphql/ExperimentHandlerTest.java",
                "polymon/services/SchedulerTests.java",
                "polymon/dao/ExperimentDaoIT.java",
                "firewatch/src/components/__tests__/table.tsx",
                "firewatch/src/components/ExperimentTable.test.tsx",
                "firewatch/src/api/client.test.ts",
                "firewatch/src/api/client.spec.ts",
                "firewatch/src/api/view.spec.tsx"
            })
    void tests(String path) {
        assertThat(layer(path)).isEqualTo("tests");
        assertThat(RULES.layer(RepoPath.of(path)).testOnly()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "README.md",
                "polymon/CLAUDE.md",
                "firewatch/docs/architecture.png",
                "docs/guide.adoc",
                "opal/notes.rst"
            })
    void docs(String path) {
        assertThat(layer(path)).isEqualTo("docs");
        assertThat(RULES.layer(RepoPath.of(path)).docsOnly()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "polymon/generated/ExperimentT.java",
                "firewatch/src/__generated__/graphql.ts",
                "polymon/model/Experiment.generated.java",
                "firewatch/src/api/types.generated.ts",
                "firewatch/src/api/hooks.generated.tsx"
            })
    void generated(String path) {
        assertThat(layer(path)).isEqualTo("generated");
    }

    @ParameterizedTest
    @ValueSource(strings = {"polymon/Main.java", "opal/tools/run.py", "scripts/release.sh"})
    void anythingElseIsTheFallback(String path) {
        assertThat(layer(path)).isEqualTo("other");
        assertThat(RULES.layer(RepoPath.of(path)).weight()).isEqualTo(1.0);
    }

    @ParameterizedTest
    @CsvSource({
        // generated before tests: a generated test fixture is generated
        "polymon/generated/test/FixtureT.java, generated",
        // tests before the code layers
        "polymon/handlers/graphql/test/WiringTest.java, tests",
        "polymon/dao/ExperimentDaoTest.java, tests",
        // docs before frontend
        "firewatch/README.md, docs",
        // build before frontend
        "firewatch/BUILD.bazel, build",
        // migrations before dao
        "polymon/dao/migrations/V3__x.sql, migrations",
        // frontend before graphql
        "firewatch/src/graphql/queries.ts, frontend",
        // graphql before rest and services
        "polymon/handlers/graphql/rest/ExperimentService.java, graphql",
        // rest before dao
        "polymon/rest/dao/Reader.java, rest",
        // dao before services
        "polymon/services/ExperimentDao.java, dao",
        // services before model
        "polymon/model/ExperimentService.java, services",
        // model before config
        "polymon/config/model/Flag.java, model"
    })
    void theFirstMatchingRuleWins(String path, String layer) {
        assertThat(layer(path)).isEqualTo(layer);
    }

    @Test
    void weightsRankTheRiskyLayersHighest() {
        assertThat(RULES.layers())
                .extracting(Layer::name)
                .containsExactly(
                        "generated",
                        "tests",
                        "docs",
                        "build",
                        "migrations",
                        "frontend",
                        "graphql",
                        "rest",
                        "dao",
                        "services",
                        "model",
                        "config",
                        "other");
        double graphql = RULES.layer(RepoPath.of("a/graphql/A.java")).weight();
        double tests = RULES.layer(RepoPath.of("a/ATest.java")).weight();
        double docs = RULES.layer(RepoPath.of("a/A.md")).weight();
        assertThat(graphql).isGreaterThan(tests).isGreaterThan(docs);
        assertThat(RULES.layers())
                .filteredOn(Layer::testOnly)
                .extracting(Layer::name)
                .containsExactly("tests");
        assertThat(RULES.layers())
                .filteredOn(Layer::docsOnly)
                .extracting(Layer::name)
                .containsExactly("docs");
    }

    @Test
    void skillReferencesFollowTheTopDirectory() {
        assertThat(RULES.skillReferences(RepoPath.of("polymon/handlers/graphql/A.java")))
                .containsExactly("backend-polymon.md");
        assertThat(RULES.skillReferences(RepoPath.of("firewatch/src/A.tsx"))).containsExactly("frontend.md");
        assertThat(RULES.skillReferences(RepoPath.of("opal/tools/Run.java"))).containsExactly("opal-tools.md");
        assertThat(RULES.skillReferences(RepoPath.of("opal/tests/scenarios/Login.java")))
                .containsExactly("opal-tools.md", "opal-scenario-tests.md");
        assertThat(RULES.skillReferences(RepoPath.of("opal/tests/LoginScenarioTest.java")))
                .containsExactly("opal-tools.md", "opal-scenario-tests.md");
        assertThat(RULES.skillReferences(RepoPath.of("maven_install.json"))).isEmpty();
    }

    @Test
    void aReferenceMatchedTwiceIsListedOnce() {
        LayerRules rules = LayerRules.parse("""
                {"layers": [], "fallback": {"name": "x", "weight": 1},
                 "references": [{"reference": "a.md", "paths": ["*.java"]},
                                {"reference": "b.md", "paths": ["**"]},
                                {"reference": "a.md", "paths": ["src/**"]}]}
                """);

        assertThat(rules.skillReferences(RepoPath.of("src/A.java"))).containsExactly("a.md", "b.md");
        assertThat(rules.layer(RepoPath.of("src/A.java"))).isEqualTo(new Layer("x", 1, false, false));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "not json",
                "{\"fallback\": {\"name\": \"x\", \"weight\": 1}, \"references\": []}",
                "{\"layers\": [], \"references\": []}",
                "{\"layers\": [], \"fallback\": {\"name\": \"x\", \"weight\": 1}}",
                "{\"layers\": [], \"fallback\": {\"name\": \"x\", \"weight\": \"1\"}, \"references\": []}",
                "{\"layers\": [], \"fallback\": {\"weight\": 1}, \"references\": []}",
                "{\"layers\": [], \"fallback\": {\"name\": \"x\", \"weight\": -1}, \"references\": []}",
                "{\"layers\": [], \"fallback\": [], \"references\": []}",
                "{\"layers\": {}, \"fallback\": {\"name\": \"x\", \"weight\": 1}, \"references\": []}",
                "{\"layers\": [{\"name\": \"a\", \"weight\": 1, \"paths\": []}],"
                        + " \"fallback\": {\"name\": \"x\", \"weight\": 1}, \"references\": []}",
                "{\"layers\": [{\"name\": \"a\", \"weight\": 1}],"
                        + " \"fallback\": {\"name\": \"x\", \"weight\": 1}, \"references\": []}",
                "{\"layers\": [{\"name\": \"a\", \"weight\": 1, \"paths\": [1]}],"
                        + " \"fallback\": {\"name\": \"x\", \"weight\": 1}, \"references\": []}",
                "{\"layers\": [{\"name\": \"a\", \"weight\": 1, \"paths\": [\"/abs\"]}],"
                        + " \"fallback\": {\"name\": \"x\", \"weight\": 1}, \"references\": []}",
                "{\"layers\": [{\"name\": \"a\", \"weight\": 1, \"testOnly\": \"yes\", \"paths\": [\"*\"]}],"
                        + " \"fallback\": {\"name\": \"x\", \"weight\": 1}, \"references\": []}",
                "{\"layers\": [{\"name\": \"a\", \"weight\": 1, \"paths\": [\"*\"]},"
                        + " {\"name\": \"a\", \"weight\": 2, \"paths\": [\"*\"]}],"
                        + " \"fallback\": {\"name\": \"x\", \"weight\": 1}, \"references\": []}",
                "{\"layers\": [{\"name\": \"x\", \"weight\": 1, \"paths\": [\"*\"]}],"
                        + " \"fallback\": {\"name\": \"x\", \"weight\": 1}, \"references\": []}",
                "{\"layers\": [], \"fallback\": {\"name\": \"x\", \"weight\": 1},"
                        + " \"references\": [{\"paths\": [\"*\"]}]}"
            })
    void malformedRulesAreRefused(String json) {
        assertThatThrownBy(() -> LayerRules.parse(json)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aTestNameCountsUnlessTheIndexSaysTheFileHoldsNoTest() {
        RepoPath ab = RepoPath.of("polymon/stats/ABTest.java");
        assertThat(RULES.layer(ab).name()).isEqualTo("tests");
        assertThat(RULES.layer(ab, java.util.Optional.empty()).name()).isEqualTo("tests");
        assertThat(RULES.layer(ab, java.util.Optional.of(true)).name()).isEqualTo("tests");
        assertThat(RULES.layer(ab, java.util.Optional.of(false)).name()).isEqualTo("other");
        // A test directory says so whatever the index finds
        assertThat(RULES.layer(RepoPath.of("polymon/src/test/java/a/Fixture.java"), java.util.Optional.of(false))
                        .name())
                .isEqualTo("tests");
        assertThat(RULES.layer(RepoPath.of("polymon/services/ABTest.java"), java.util.Optional.of(false))
                        .name())
                .isEqualTo("services");
    }

    @ParameterizedTest
    @CsvSource({
        "polymon/docs/DocsHandler.java, other",
        "firewatch/src/docs/Viewer.tsx, frontend",
        "polymon/docs/guide.txt, docs",
        "firewatch/src/migrations/cacheV2.ts, frontend",
        "firewatch/src/migration/state.js, frontend",
        "opal/migrations/V2__x.sql, migrations",
        "polymon/db/migrations/Mig.java, migrations"
    })
    void codeUnderDocsAndFrontendMigrationsKeepTheirOwnLayer(String path, String expected) {
        assertThat(layer(path)).isEqualTo(expected);
    }

    @Test
    void exceptAndTestNamePathsAreRead() {
        LayerRules rules = LayerRules.parse("""
                {"layers": [{"name": "t", "weight": 0.5, "testOnly": true, "paths": ["**/test/**"],
                             "testNamePaths": ["*Check.java"], "except": ["**/test/data/**"]}],
                 "fallback": {"name": "x", "weight": 1}, "references": []}
                """);

        assertThat(rules.layer(RepoPath.of("a/FooCheck.java")).name()).isEqualTo("t");
        assertThat(rules.layer(RepoPath.of("a/FooCheck.java"), java.util.Optional.of(false))
                        .name())
                .isEqualTo("x");
        assertThat(rules.layer(RepoPath.of("a/test/data/Foo.java")).name()).isEqualTo("x");
        assertThat(rules.layer(RepoPath.of("a/test/Foo.java")).name()).isEqualTo("t");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"layers\": [{\"name\": \"a\", \"weight\": 1, \"paths\": [\"*\"], \"testNamePaths\": [\"*T.java\"]}],"
                        + " \"fallback\": {\"name\": \"x\", \"weight\": 1}, \"references\": []}",
                "{\"layers\": [{\"name\": \"a\", \"weight\": 1, \"paths\": [\"*\"], \"except\": \"*.java\"}],"
                        + " \"fallback\": {\"name\": \"x\", \"weight\": 1}, \"references\": []}",
                "{\"layers\": [{\"name\": \"a\", \"weight\": 1, \"paths\": [\"*\"], \"except\": [3]}],"
                        + " \"fallback\": {\"name\": \"x\", \"weight\": 1}, \"references\": []}"
            })
    void badExceptOrTestNamePathsAreRefused(String json) {
        assertThatThrownBy(() -> LayerRules.parse(json)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void flagsAreRead() {
        LayerRules rules = LayerRules.parse("""
                {"layers": [{"name": "t", "weight": 0.5, "testOnly": true, "paths": ["*Test.java"]},
                            {"name": "d", "weight": 0.25, "docsOnly": true, "testOnly": false, "paths": ["*.md"]}],
                 "fallback": {"name": "x", "weight": 1}, "references": []}
                """);

        assertThat(rules.layer(RepoPath.of("a/FooTest.java"))).isEqualTo(new Layer("t", 0.5, true, false));
        assertThat(rules.layer(RepoPath.of("a/b.md"))).isEqualTo(new Layer("d", 0.25, false, true));
    }
}
