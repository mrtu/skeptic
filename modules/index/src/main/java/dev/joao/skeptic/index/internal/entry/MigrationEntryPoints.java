package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.EntryDetail;
import dev.joao.skeptic.index.internal.extract.SymbolIds;
import dev.joao.skeptic.index.internal.extract.UnitContext;
import dev.joao.skeptic.index.internal.extract.UnitVisitor;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.TypeDeclaration;

/**
 * Flyway Java migrations (DESIGN §9.5): concrete subtypes of {@code BaseJavaMigration} or {@code JavaMigration},
 * whose {@code migrate} runs once per database. Displayed by class name, {@code Migration V12__AddIndex}.
 */
final class MigrationEntryPoints implements UnitVisitor {

    private static final Set<String> MIGRATIONS = Set.of("BaseJavaMigration", "JavaMigration");

    @Override
    public void visit(UnitContext context) {
        context.unit().accept(new ASTVisitor() {
            @Override
            public boolean visit(TypeDeclaration node) {
                ITypeBinding binding = node.resolveBinding();
                if (binding != null
                        && Ast.isConcreteClass(binding)
                        && Ast.hasSupertype(binding, Ast.named(MIGRATIONS))) {
                    migration(context, node, binding);
                }
                return true;
            }
        });
    }

    private static void migration(UnitContext context, TypeDeclaration node, ITypeBinding binding) {
        Optional<String> classId = SymbolIds.type(binding);
        Optional<String> migrate = Ast.concreteMethod(binding, "migrate", 1).flatMap(SymbolIds::method);
        if (classId.isEmpty() || migrate.isEmpty()) {
            return;
        }
        context.sink()
                .entryPoint(new EntryPointFact(
                        SymbolId.of(migrate.get()),
                        EntryPointKind.MIGRATION,
                        "Migration " + node.getName().getIdentifier(),
                        false,
                        Map.of(EntryDetail.CLASS, classId.get(), EntryDetail.AT, Ast.at(context, node.getName()))));
    }
}
