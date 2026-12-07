package dev.joao.skeptic.ai.stream;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.ai.internal.stream.LineReader;
import dev.joao.skeptic.ai.internal.stream.StreamParserImpl;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Hostile and odd input from the wave 2a review of AI-3 (A1, A2, A5, A6). */
class StreamParserHardeningTest {
    private static final String INIT = "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":\"s\"}\n";
    private static final String RESULT = "{\"type\":\"result\",\"subtype\":\"success\"}\n";

    private static List<StreamEvent> parse(String s) throws Exception {
        return StreamParsers.create()
                .parse(new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8)))
                .toList();
    }

    /** {@code n} bytes of {@code b}, produced on demand, never held. */
    private static InputStream repeat(byte b, long n) {
        return new InputStream() {
            long left = n;

            @Override
            public int read() {
                if (left == 0) {
                    return -1;
                }
                left--;
                return b;
            }

            @Override
            public int read(byte[] buf, int off, int len) {
                if (left == 0) {
                    return -1;
                }
                int k = (int) Math.min(len, left);
                java.util.Arrays.fill(buf, off, off + k, b);
                left -= k;
                return k;
            }
        };
    }

    private static InputStream concat(InputStream... parts) {
        return new SequenceInputStream(Collections.enumeration(List.of(parts)));
    }

    private static InputStream text(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aLongRunOfBlankLinesParsesWithoutRecursion() throws Exception {
        // A1: 20,000 newlines overflowed the stack when each blank line recursed
        int blanks = 200_000;
        List<StreamEvent> events = StreamParsers.create()
                .parse(concat(text(INIT), repeat((byte) '\n', blanks), text(RESULT)))
                .toList();
        assertThat(events).hasSize(2);
        assertThat(events.get(0)).isInstanceOf(SystemInitEvent.class);
        assertThat(events.get(1)).isInstanceOf(ResultEvent.class);
        assertThat(events.get(1).offset()).isEqualTo(INIT.length() + blanks);
    }

    @Test
    void anOverlongLineIsSkippedWithABoundedExcerptAndOffsetsStayRight() throws Exception {
        // A2 with the default cap: a line just over 32 MiB, generated lazily
        long longLine = LineReader.DEFAULT_MAX_LINE_BYTES + 10L;
        List<StreamEvent> events = StreamParsers.create()
                .parse(concat(text(INIT), repeat((byte) 'x', longLine), text("\n" + RESULT)))
                .toList();

        assertThat(events).hasSize(3);
        ParseProblemEvent problem = (ParseProblemEvent) events.get(1);
        assertThat(problem.offset()).isEqualTo(INIT.length());
        assertThat(problem.length()).isEqualTo((int) longLine + 1);
        assertThat(problem.problem()).contains("over the limit");
        assertThat(problem.line()).hasValueSatisfying(l -> assertThat(l).hasSize(StreamParserImpl.EXCERPT_BYTES));
        assertThat(events.get(2)).isInstanceOf(ResultEvent.class);
        assertThat(events.get(2).offset()).isEqualTo(INIT.length() + longLine + 1);
    }

    @Test
    void aLineAtTheCapStillParsesAndOneByteMoreDoesNot() throws Exception {
        String json = "{\"type\":\"result\",\"subtype\":\"success\",\"pad\":\"" + "y".repeat(40) + "\"}";
        int cap = json.length();
        List<StreamEvent> atCap =
                new StreamParserImpl(cap).parse(text(json + "\n")).toList();
        assertThat(atCap).singleElement().isInstanceOf(ResultEvent.class);

        List<StreamEvent> over =
                new StreamParserImpl(cap - 1).parse(text(json + "\n" + RESULT)).toList();
        assertThat(over).hasSize(2);
        assertThat(over.get(0)).isInstanceOf(ParseProblemEvent.class);
        assertThat(over.get(1).offset()).isEqualTo(json.length() + 1);
    }

    @Test
    void anInvalidLineKeepsOnlyABoundedExcerpt() throws Exception {
        String garbage = "{" + "z".repeat(100_000);
        List<StreamEvent> events = parse(garbage + "\n" + RESULT);
        ParseProblemEvent problem = (ParseProblemEvent) events.get(0);
        assertThat(problem.problem()).startsWith("Invalid JSON");
        assertThat(problem.line())
                .hasValueSatisfying(l -> assertThat(l.length()).isLessThanOrEqualTo(StreamParserImpl.EXCERPT_BYTES));
        assertThat(problem.length()).isEqualTo(garbage.length() + 1);
    }

    @Test
    void arrayShapedToolResultContentIsJoined() throws Exception {
        // A5
        String user = "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"t1\","
                + "\"content\":[{\"type\":\"text\",\"text\":\"hi\"},{\"type\":\"image\",\"source\":{}},"
                + "{\"type\":\"text\",\"text\":\"there\"}]},"
                + "{\"type\":\"tool_result\",\"tool_use_id\":\"t2\",\"content\":\"plain\"}]}}\n";
        UserMessageEvent event = (UserMessageEvent) parse(user).getFirst();
        assertThat(event.content())
                .extracting(UserMessageEvent.ToolResultBlock::content)
                .containsExactly("hi\nthere", "plain");
    }

    @Test
    void thinkingAndUnknownAssistantBlocksAreKept() throws Exception {
        // A5
        String assistant = "{\"type\":\"assistant\",\"message\":{\"id\":\"m\",\"content\":["
                + "{\"type\":\"thinking\",\"thinking\":\"hmm\"},{\"type\":\"text\",\"text\":\"t\"},"
                + "{\"type\":\"future_block\",\"x\":1}]}}\n";
        AssistantMessageEvent event = (AssistantMessageEvent) parse(assistant).getFirst();
        assertThat(event.content()).hasSize(3);
        assertThat(event.content().get(0)).isInstanceOf(AssistantMessageEvent.OtherBlock.class);
        assertThat(event.content().get(0).type()).isEqualTo("thinking");
        assertThat(event.content().get(1)).isInstanceOf(AssistantMessageEvent.TextBlock.class);
        assertThat(event.content().get(2).type()).isEqualTo("future_block");
        assertThat(event.content().get(2).rawJson().path("x").asInt()).isEqualTo(1);
    }

    @Test
    void oddShapedValuesDoNotTurnAValidLineIntoInvalidJson() throws Exception {
        // A6: an object where a string is expected, in every field the typed view reads
        String init = "{\"type\":\"system\",\"subtype\":\"init\",\"session_id\":{\"a\":1},\"skills\":[{\"a\":1},"
                + "\"code-review\"],\"tools\":[\"Bash\",[1],null,7],\"mcp_servers\":[{\"name\":[],\"status\":{}},3],"
                + "\"model\":[\"m\"],\"permissionMode\":{}}\n";
        String assistant = "{\"type\":\"assistant\",\"message\":{\"id\":[],\"content\":[{\"type\":{},\"text\":[]},"
                + "{\"type\":\"tool_use\",\"id\":{},\"name\":[]}]}}\n";
        String user = "{\"type\":\"user\",\"message\":{\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":[],"
                + "\"content\":{\"x\":1},\"is_error\":\"yes\"}]}}\n";
        String result = "{\"type\":\"result\",\"subtype\":[],\"terminal_reason\":{},\"num_turns\":\"x\","
                + "\"total_cost_usd\":{},\"usage\":[],\"modelUsage\":{\"m\":[]},\"permission_denials\":[{\"tool_name\":{}}]}\n";

        List<StreamEvent> events = parse(init + assistant + user + result);

        assertThat(events).noneMatch(e -> e instanceof ParseProblemEvent);
        SystemInitEvent parsed = (SystemInitEvent) events.get(0);
        assertThat(parsed.skills()).containsExactly("code-review");
        assertThat(parsed.tools()).containsExactly("Bash");
        assertThat(events.get(1)).isInstanceOf(AssistantMessageEvent.class);
        assertThat(events.get(2)).isInstanceOf(UserMessageEvent.class);
        assertThat(events.get(3)).isInstanceOf(ResultEvent.class);
    }
}
