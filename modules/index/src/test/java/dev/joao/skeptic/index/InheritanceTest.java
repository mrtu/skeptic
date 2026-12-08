package dev.joao.skeptic.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

/**
 * Overrides implemented by inheritance, super calls and the superclass constructor of a generic anonymous class
 * (FIX-15 I-3, I-4, G-1).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class InheritanceTest {

    static final CommitSha COMMIT = IndexFixture.sha('9');

    static final String SOURCE = """
            package p;

            interface I { void m(); }
            interface J extends I { void m(); void n(); }
            interface K { default void k() {} }

            class B {
                public void m() {}
                public void n() {}
                public void k() {}
            }

            class C extends B implements I {}

            class D extends B implements J, K {}

            class E extends C {}

            class F extends B implements I {
                @Override public void m() { super.m(); }
            }

            abstract class Base { void run() {} }

            class A1 extends Base {
                @Override void run() { super.run(); }
                Runnable later() { return super::run; }
            }

            class G<T> {
                G(T t) {}
                G(T t, int n) {}
            }

            class Use {
                Object make() { return new G<String>("x") { }; }
                Object two() { return new G<java.util.List<String>>(null, 2) { }; }
                Runnable task() { return new Runnable() { public void run() { B b = new C(); b.m(); } }; }
            }

            interface I2 { void p(); }
            interface J2 extends I2 { void p(); }
            class B2 { public void p() {} }
            class D2 extends B2 implements J2 {}
            class F2 extends B2 implements I2 { public void p() {} }

            interface Sized { int size(); }
            class Names extends java.util.ArrayList<String> implements Sized {}
            interface Generic<T> { void take(T t); }
            class Taker { public void take(String s) {} }
            class StringTaker extends Taker implements Generic<String> {}
            """;

    private IndexFixture fixture;
    private SqliteCodeFacts facts;
    private IndexReport report;

    @BeforeAll
    void index(@TempDir Path temp) {
        fixture = new IndexFixture(temp);
        report = fixture.index(COMMIT, Map.of("p/P.java", SOURCE));
        facts = fixture.facts();
    }

    @AfterAll
    void close() {
        fixture.close();
    }

    private static SymbolId s(String id) {
        return SymbolId.of(id);
    }

    @Test
    void indexes() {
        assertThat(report.state()).as(report.error().orElse("")).isEqualTo(IndexStatus.State.READY);
    }

    @Test
    void anInheritedMethodOverridesTheInterfaceMethodItImplements() {
        // C extends B implements I: B#m implements I#m for C
        assertThat(facts.overriddenBy(COMMIT, s("p.I#m()"))).contains(s("p.B#m()"), s("p.F#m()"));
        // J#m overrides I#m, so B#m implements J#m for D, the nearest declaration
        assertThat(facts.overriddenBy(COMMIT, s("p.J#m()"))).containsExactly(s("p.B#m()"));
        assertThat(facts.overriddenBy(COMMIT, s("p.J#n()"))).containsExactly(s("p.B#n()"));
        // A class method wins over a default method
        assertThat(facts.overriddenBy(COMMIT, s("p.K#k()"))).containsExactly(s("p.B#k()"));
        assertThat(facts.overrides(COMMIT, s("p.B#m()"))).containsExactlyInAnyOrder(s("p.I#m()"), s("p.J#m()"));
        // B#n implements J#n for D, and nothing for B itself
        assertThat(facts.overrides(COMMIT, s("p.B#n()"))).containsExactly(s("p.J#n()"));
        assertThat(facts.overrides(COMMIT, s("p.J#m()"))).containsExactly(s("p.I#m()"));
    }

    @Test
    void onlyTheNearestInterfaceDeclarationAndOnlyInheritedImplementationsCount() {
        // D2 reaches I2#p only through J2#p, which overrides it, so B2#p implements J2#p alone
        assertThat(facts.overrides(COMMIT, s("p.B2#p()"))).containsExactly(s("p.J2#p()"));
        // F2 declares p itself: its own override search records it, and B2#p is not an implementation of I2#p
        assertThat(facts.overriddenBy(COMMIT, s("p.I2#p()"))).containsExactlyInAnyOrder(s("p.J2#p()"), s("p.F2#p()"));
    }

    @Test
    void aLibraryImplementationIsNotRecordedButAGenericOneIsByItsDeclaration() {
        assertThat(facts.overriddenBy(COMMIT, s("p.Sized#size()"))).isEmpty();
        assertThat(facts.overriddenBy(COMMIT, s("p.Generic#take(java.lang.Object)")))
                .containsExactly(s("p.Taker#take(java.lang.String)"));
    }

    @Test
    void superCallsAreMarkedAsStaticallyBound() {
        assertThat(facts.referencesFrom(COMMIT, s("p.F#m()")))
                .filteredOn(r -> r.kind() != ReferenceKind.TYPE_USE)
                .extracting(r -> r.target().value(), ReferenceFact::kind, ReferenceFact::confidence)
                .containsExactly(tuple("p.B#m()", ReferenceKind.SUPER_CALL, Confidence.RESOLVED));
        assertThat(facts.referencesFrom(COMMIT, s("p.A1#run()")))
                .filteredOn(r -> r.kind() != ReferenceKind.TYPE_USE)
                .extracting(r -> r.target().value(), ReferenceFact::kind)
                .containsExactly(tuple("p.Base#run()", ReferenceKind.SUPER_CALL));
        assertThat(facts.referencesFrom(COMMIT, s("p.A1#later()")))
                .filteredOn(r -> r.target().value().equals("p.Base#run()"))
                .extracting(ReferenceFact::kind)
                .containsExactly(ReferenceKind.SUPER_CALL);
        // An ordinary virtual call stays a CALL
        assertThat(facts.referencesFrom(COMMIT, s("p.Use$3#run()")))
                .filteredOn(r -> r.target().value().equals("p.B#m()"))
                .extracting(ReferenceFact::kind)
                .containsExactly(ReferenceKind.CALL);
    }

    @Test
    void anAnonymousClassCallsTheSuperclassConstructorAsDeclared() {
        assertThat(facts.referencesFrom(COMMIT, s("p.Use#make()")))
                .filteredOn(r -> r.kind() == ReferenceKind.CONSTRUCTOR_CALL)
                .extracting(r -> r.target().value())
                .containsExactly("p.G#G(java.lang.Object)");
        assertThat(facts.referencesFrom(COMMIT, s("p.Use#two()")))
                .filteredOn(r -> r.kind() == ReferenceKind.CONSTRUCTOR_CALL)
                .extracting(r -> r.target().value())
                .containsExactly("p.G#G(java.lang.Object,int)");
        assertThat(facts.symbol(COMMIT, s("p.G#G(java.lang.Object)"))).isPresent();
    }
}
