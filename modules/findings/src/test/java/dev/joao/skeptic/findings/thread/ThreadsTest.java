package dev.joao.skeptic.findings.thread;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import dev.joao.skeptic.findings.events.FindingEvents;
import dev.joao.skeptic.findings.testing.History;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A finding's thread: append-only, bounded, untrusted text kept as given but for control characters (§1). */
class ThreadsTest {
    private final ThreadFixture f = new ThreadFixture();
    private final Threads threads = f.threads;

    @AfterEach
    void close() {
        f.close();
    }

    private PostOutcome post(Author author, String text) {
        return threads.post(
                f.open,
                author,
                text,
                Optional.empty(),
                Optional.empty(),
                Optional.of(ThreadFixture.HEAD),
                replyTo(author));
    }

    private Optional<String> replyTo(Author author) {
        return author.kind() == Author.Kind.USER ? Optional.empty() : Optional.of(f.openQuestion);
    }

    private static ThreadMessage posted(PostOutcome outcome) {
        assertThat(outcome).isInstanceOf(PostOutcome.Posted.class);
        return ((PostOutcome.Posted) outcome).message();
    }

    private static PostOutcome.Refused refused(PostOutcome outcome) {
        assertThat(outcome).isInstanceOf(PostOutcome.Refused.class);
        return (PostOutcome.Refused) outcome;
    }

    private FindingEvents events() {
        return FindingsModule.events(f.db.dataSource(), f.ids);
    }

    @Test
    void aMessageIsStoredWithItsAuthorHeadAndJobAndWritesItsEvent() {
        JobId job = JobId.of(f.ids.next());
        ThreadMessage m = posted(threads.post(
                f.open,
                Author.user(" joao "),
                "Is the org checked?",
                Optional.of("stack trace\n  at OrgFilter"),
                Optional.of(job),
                Optional.of(ThreadFixture.HEAD),
                Optional.empty()));

        assertThat(m.author()).isEqualTo(Author.user("joao"));
        assertThat(m.context()).contains("stack trace\n  at OrgFilter");
        assertThat(m.job()).contains(job);
        assertThat(m.createdAt()).isEqualTo(Instant.parse("2026-03-10T10:00:00Z"));
        assertThat(threads.of(f.open)).last().isEqualTo(m);
        assertThat(threads.size(f.open)).isEqualTo(2);

        FindingEvent event = events().of(f.open, Optional.empty(), 1).getFirst();
        assertThat(event.operation()).isEqualTo(EventOperation.MESSAGE_POSTED);
        assertThat(event.actor()).isEqualTo(Actor.user("joao"));
        assertThat(event.refs().message()).contains(m.id());
        assertThat(event.head()).contains(ThreadFixture.HEAD);
    }

    @Test
    void anAgentMessageIsTheJobsAndASystemMessageSkepticsInTheHistory() {
        JobId job = JobId.of(f.ids.next());
        posted(threads.post(
                f.open,
                Author.agent(),
                "Agreed.",
                Optional.empty(),
                Optional.of(job),
                Optional.of(ThreadFixture.HEAD),
                Optional.of(f.openQuestion)));
        assertThat(events().of(f.open, Optional.empty(), 1).getFirst().actor()).isEqualTo(Actor.askJob(job));

        posted(post(Author.system(), "The agent gave no reply"));
        assertThat(events().of(f.open, Optional.empty(), 1).getFirst().actor()).isEqualTo(Actor.system());
    }

    @Test
    void hostileTextIsStoredAsGivenButForControlCharacters() {
        String hostile = "<img src=x onerror=alert(1)> <!-- hidden --> ‮evil‬ a‍b @org/team";
        ThreadMessage m = posted(post(Author.user("joao"), hostile + "\u0007\u001b[31m\r\nline two\u0085\tend"));

        assertThat(m.text()).isEqualTo(hostile + "[31m\nline two\tend");
        assertThat(threads.of(f.open).getLast().text()).isEqualTo(m.text());
    }

    @Test
    void textIsBoundedInCodePoints() {
        String astral = "😀";
        posted(post(Author.user("joao"), astral.repeat(Threads.MAX_TEXT)));
        assertThat(refused(post(Author.user("joao"), "a".repeat(Threads.MAX_TEXT + 1)))
                        .reasons())
                .containsExactly("the message has 4001 characters, the most is 4000");
        assertThat(refused(post(Author.agent(), "a".repeat(Threads.MAX_TEXT + 1)))
                        .refusal())
                .isEqualTo(PostOutcome.Refusal.INVALID);
        posted(post(Author.system(), "a".repeat(Threads.MAX_SYSTEM)));
        refused(post(Author.system(), "a".repeat(Threads.MAX_SYSTEM + 1)));
        refused(post(Author.user("joao"), " \n\t "));
        assertThat(threads.size(f.open)).isEqualTo(3);
    }

    @Test
    void contextIsAUsersAndBounded() {
        PostOutcome tooLong = threads.post(
                f.open,
                Author.user("joao"),
                "see the log",
                Optional.of("x".repeat(Threads.MAX_CONTEXT + 1)),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());
        assertThat(refused(tooLong).reasons()).containsExactly("the context has 16001 characters, the most is 16000");
        posted(threads.post(
                f.open,
                Author.user("joao"),
                "see the log",
                Optional.of("x".repeat(Threads.MAX_CONTEXT)),
                Optional.empty(),
                Optional.empty(),
                Optional.empty()));
        PostOutcome agentContext = threads.post(
                f.open,
                Author.agent(),
                "answer",
                Optional.of("data"),
                Optional.empty(),
                Optional.empty(),
                Optional.of(f.openQuestion));
        assertThat(refused(agentContext).reasons()).containsExactly("only a user message attaches context");
    }

    @Test
    void aReplyAnswersAMessageOfTheSameThread() {
        PostOutcome other = threads.post(
                f.open,
                Author.agent(),
                "answer",
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.of(f.closedQuestion));
        assertThat(refused(other).reasons()).containsExactly("the message it answers is not in this finding's thread");
    }

    @Test
    void aFullThreadIsReadOnlyAndEveryUserMessageHasRoomForItsAnswer() {
        // The fixture posted one message: fill to 198, so a user message (which needs two places) is refused
        for (int i = 1; i < Threads.MAX_MESSAGES - 2; i++) {
            posted(post(i % 2 == 0 ? Author.user("joao") : Author.agent(), "message " + i));
        }
        assertThat(threads.size(f.open)).isEqualTo(198);
        assertThat(threads.readOnly(f.open)).isFalse();
        posted(post(Author.user("joao"), "the last question"));
        assertThat(threads.readOnly(f.open)).isTrue();

        PostOutcome.Refused full = refused(post(Author.user("joao"), "one more"));
        assertThat(full.refusal()).isEqualTo(PostOutcome.Refusal.THREAD_FULL);
        assertThat(full.reasons()).singleElement().asString().contains("199 messages", "read-only");

        posted(post(Author.agent(), "the last answer"));
        assertThat(threads.size(f.open)).isEqualTo(Threads.MAX_MESSAGES);
        assertThat(refused(post(Author.system(), "no more")).refusal()).isEqualTo(PostOutcome.Refusal.THREAD_FULL);
    }

    @Test
    void messagesAreNeverUpdatedOrDeleted() {
        assertThatThrownBy(() -> f.db.jdbc()
                        .sql("UPDATE thread_message SET text = 'changed'")
                        .update())
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> f.db.jdbc().sql("DELETE FROM thread_message").update())
                .hasMessageContaining("append-only");
        assertThat(threads.size(f.open)).isEqualTo(1);
    }

    @Test
    void aThreadWhoseFindingIsGoneStaysReadableAndTakesNoMessage() {
        History.seed(
                f.db.dataSource(),
                EventOperation.DRAFT_DISCARDED,
                rows -> rows.sql("DELETE FROM finding WHERE key = ?")
                        .param(f.open.value())
                        .update());

        assertThat(threads.of(f.open))
                .extracting(ThreadMessage::text)
                .containsExactly("Is the org checked before save?");
        assertThat(threads.readOnly(f.open)).isTrue();
        assertThat(refused(post(Author.user("joao"), "still there?")).refusal())
                .isEqualTo(PostOutcome.Refusal.NOT_FOUND);
    }

    @Test
    void anUnknownFindingHasAnEmptyThread() {
        FindingKey unknown = FindingKey.of(f.ids.next());
        assertThat(threads.of(unknown)).isEqualTo(List.of());
        assertThat(threads.size(unknown)).isZero();
    }
}
