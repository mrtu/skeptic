package dev.joao.skeptic.findings.thread;

import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.testing.AskSinkContract;
import org.junit.jupiter.api.AfterEach;

/** The findings store's {@link AskSink} keeps every rule of the contract (THR-2). */
class SqliteAskSinkContractTest extends AskSinkContract {
    private ThreadFixture fixture;

    @Override
    protected AskSink create() {
        fixture = new ThreadFixture();
        return fixture.sink;
    }

    @Override
    protected AskScope openFinding(JobId job) {
        return fixture.openScope(job);
    }

    @Override
    protected AskScope closedFinding(JobId job) {
        return fixture.closedScope(job);
    }

    @AfterEach
    void closeStore() {
        fixture.close();
    }
}
