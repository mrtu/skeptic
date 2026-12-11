package dev.joao.skeptic.analyse.signals;

import static dev.joao.skeptic.analyse.signals.Pr.src;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.signals.OutboundCallWithoutTimeoutDetector;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.plan.Signal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;

class OutboundCallWithoutTimeoutDetectorTest {
    private static final String PATH = "src/a/Client.java";
    private static final String RUN = "a.Client#run()";
    private static final String NEW_CALL = "okhttp3.OkHttpClient#newCall(okhttp3.Request)";

    private static String client(String extra, String body) {
        return src("package a;", "class Client {", "    void run() {", "        " + body, "    }", "    " + extra, "}");
    }

    private static Pr pr(String extra, String headBody) {
        Pr pr = Pr.of(Map.of(PATH, client(extra, "log();")), Map.of(PATH, client(extra, headBody)));
        for (var side : List.of(pr.base(), pr.head())) {
            side.symbol(Pr.type("a.Client", PATH, 2, 7)).symbol(Pr.method(RUN, PATH, 3, 5, "void run()"));
        }
        return pr;
    }

    @Test
    void anAddedHttpCallInAFileWithNoTimeoutIsASignal() {
        Pr pr = pr("int a;", "client.newCall(req).execute();");
        pr.head().call(RUN, NEW_CALL, PATH, 4);

        List<Signal> signals = pr.signals(new OutboundCallWithoutTimeoutDetector());

        assertThat(signals).singleElement().satisfies(s -> {
            assertThat(s.kind()).isEqualTo("outbound-call-without-timeout");
            assertThat(s.symbol()).isEqualTo(Optional.of(SymbolId.of(RUN)));
            assertThat(s.line()).isEqualTo(OptionalInt.of(4));
            assertThat(s.message()).contains("\"OkHttpClient#newCall\"");
        });
    }

    @Test
    void aTimeoutWrittenAnywhereInTheFileIsNearby() {
        Pr pr = pr(
                "OkHttpClient c = new OkHttpClient.Builder().callTimeout(5, SECONDS).build();",
                "client.newCall(req).execute();");
        pr.head().call(RUN, NEW_CALL, PATH, 4);

        assertThat(pr.signals(new OutboundCallWithoutTimeoutDetector())).isEmpty();
    }

    @Test
    void aResolvedTimeoutCallCountsToo() {
        Pr pr = pr("int a;", "client.newCall(req).execute();");
        pr.head()
                .call(RUN, NEW_CALL, PATH, 4)
                .call(RUN, "okhttp3.OkHttpClient$Builder#readTimeout(long,java.util.concurrent.TimeUnit)", PATH, 4);

        assertThat(pr.signals(new OutboundCallWithoutTimeoutDetector())).isEmpty();
    }

    @Test
    void aTimeoutNameInACommentIsNotATimeout() {
        Pr pr = pr("// readTimeout(5) is set by the caller", "client.newCall(req).execute();");
        pr.head().call(RUN, NEW_CALL, PATH, 4);

        assertThat(pr.signals(new OutboundCallWithoutTimeoutDetector())).hasSize(1);
    }

    @Test
    void aCallThatIsNotHttpIsNotASignal() {
        Pr pr = pr("int a;", "other.send(req);");
        pr.head().call(RUN, "a.Other#send(a.Request)", PATH, 4);

        assertThat(pr.signals(new OutboundCallWithoutTimeoutDetector())).isEmpty();
    }

    @Test
    void withoutTheHeadIndexItIsSkipped() {
        Pr pr = Pr.of(Map.of(PATH, client("", "log();")), Map.of(PATH, client("", "client.newCall(req);")));

        assertThat(pr.run(new OutboundCallWithoutTimeoutDetector())
                        .outcome("outbound-call-without-timeout")
                        .orElseThrow()
                        .status())
                .isEqualTo(DetectorOutcome.Status.SKIPPED);
    }
}
