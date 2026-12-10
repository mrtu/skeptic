package dev.joao.skeptic.workflows.internal.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.offset;

import dev.joao.skeptic.ai.runner.PriceTable;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TracePricesTest {

    @Test
    void theBundledTableHasTheRunnersPrices() {
        PriceTable runner = PriceTable.defaults();
        for (String model : runner.models().keySet()) {
            assertThat(TracePrices.bundled().of(model)).contains(runner.priceOf(model));
        }
    }

    @Test
    void aDatedOrTaggedIdFindsItsFamilyAndAnUnknownModelHasNoPrice() {
        TracePrices prices = new TracePrices(Map.of(
                "claude-opus-5", new PriceTable.Price(1, 1, 1, 1),
                "claude-opus-5-5", new PriceTable.Price(2, 2, 2, 2)));
        assertThat(prices.of("claude-opus-5-5@20261101")).contains(new PriceTable.Price(2, 2, 2, 2));
        assertThat(prices.of("claude-opus-5-5[1m]")).contains(new PriceTable.Price(2, 2, 2, 2));
        assertThat(prices.of("claude-opus-5-1")).contains(new PriceTable.Price(1, 1, 1, 1));
        assertThat(prices.of("claude-opus-55")).isEmpty();
        assertThat(prices.of("gpt")).isEmpty();
        assertThat(prices.of("")).isEmpty();
    }

    @Test
    void theHaikuRatesReproduceARecordedCost() {
        // normal-run.jsonl: 2 in, 6,210 cache writes, 65 out cost 0.00080895
        double cost =
                TracePrices.cost(TracePrices.bundled().of("claude-haiku-5-5").orElseThrow(), 2, 65, 6_210, 0);
        assertThat(cost).isCloseTo(0.00080895, offset(1e-12));
    }

    @Test
    void aBrokenTableIsRefused() throws IOException {
        assertThatThrownBy(() -> read("{}")).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> read("{\"models\":{\"m\":{\"input\":1,\"output\":1,\"cacheWrite\":1}}}"))
                .hasMessageContaining("cacheRead");
        assertThatThrownBy(
                        () -> read("{\"models\":{\"m\":{\"input\":-1,\"output\":1,\"cacheWrite\":1,\"cacheRead\":1}}}"))
                .hasMessageContaining("input");
        assertThat(read("{\"models\":{\"m\":{\"input\":1,\"output\":2,\"cacheWrite\":3,\"cacheRead\":4}}}")
                        .of("m"))
                .contains(new PriceTable.Price(1, 2, 3, 4));
    }

    private static TracePrices read(String json) throws IOException {
        return TracePrices.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }
}
