package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.index.internal.extract.SymbolIds;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.AnnotationTypeDeclaration;
import org.eclipse.jdt.core.dom.AnnotationTypeMemberDeclaration;
import org.eclipse.jdt.core.dom.AnonymousClassDeclaration;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.EnumConstantDeclaration;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.eclipse.jdt.core.dom.Initializer;
import org.eclipse.jdt.core.dom.LambdaExpression;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;

/**
 * The ids the core extraction gives a unit's lambdas, {@code <member>$lambda<n>} numbered in source order within
 * their member (DESIGN §9.3, {@code FactExtractor}), so an entry point can name a lambda as its symbol. Members
 * without a binding have no id here, and their lambdas none either.
 */
final class LambdaIds {

    private final Map<LambdaExpression, String> ids = new HashMap<>();

    private LambdaIds() {}

    static LambdaIds of(CompilationUnit unit) {
        LambdaIds lambdaIds = new LambdaIds();
        unit.accept(lambdaIds.new Numbering());
        return lambdaIds;
    }

    Optional<String> id(LambdaExpression lambda) {
        return Optional.ofNullable(ids.get(lambda));
    }

    private final class Numbering extends ASTVisitor {
        /** The id lambdas are numbered under, empty for a member without a binding. */
        private final Deque<Optional<String>> bases = new ArrayDeque<>();

        private final Deque<Optional<String>> types = new ArrayDeque<>();
        private final Map<String, Integer> counters = new HashMap<>();

        Numbering() {
            super(false);
        }

        private boolean enterType(AbstractTypeDeclaration node) {
            ITypeBinding binding = node.resolveBinding();
            Optional<String> id = binding == null ? Optional.empty() : SymbolIds.type(binding);
            types.push(id);
            bases.push(id.map(t -> t + "#<init>"));
            return true;
        }

        private void leaveType() {
            types.pop();
            bases.pop();
        }

        @Override
        public boolean visit(TypeDeclaration node) {
            return enterType(node);
        }

        @Override
        public void endVisit(TypeDeclaration node) {
            leaveType();
        }

        @Override
        public boolean visit(EnumDeclaration node) {
            return enterType(node);
        }

        @Override
        public void endVisit(EnumDeclaration node) {
            leaveType();
        }

        @Override
        public boolean visit(AnnotationTypeDeclaration node) {
            return enterType(node);
        }

        @Override
        public void endVisit(AnnotationTypeDeclaration node) {
            leaveType();
        }

        @Override
        public boolean visit(RecordDeclaration node) {
            return enterType(node);
        }

        @Override
        public void endVisit(RecordDeclaration node) {
            leaveType();
        }

        @Override
        public boolean visit(AnonymousClassDeclaration node) {
            ITypeBinding binding = node.resolveBinding();
            Optional<String> id = binding == null ? Optional.empty() : SymbolIds.type(binding);
            types.push(id);
            bases.push(id.map(t -> t + "#<init>"));
            return true;
        }

        @Override
        public void endVisit(AnonymousClassDeclaration node) {
            leaveType();
        }

        @Override
        public boolean visit(MethodDeclaration node) {
            bases.push(Optional.ofNullable(node.resolveBinding()).flatMap(SymbolIds::method));
            return true;
        }

        @Override
        public void endVisit(MethodDeclaration node) {
            bases.pop();
        }

        @Override
        public boolean visit(AnnotationTypeMemberDeclaration node) {
            bases.push(currentType().map(t -> t + "#" + node.getName().getIdentifier() + "()"));
            return true;
        }

        @Override
        public void endVisit(AnnotationTypeMemberDeclaration node) {
            bases.pop();
        }

        @Override
        public boolean visit(Initializer node) {
            boolean isStatic = Modifier.isStatic(node.getModifiers());
            bases.push(currentType().map(t -> t + (isStatic ? "#<clinit>" : "#<init>")));
            return true;
        }

        @Override
        public void endVisit(Initializer node) {
            bases.pop();
        }

        @Override
        public boolean visit(FieldDeclaration field) {
            for (Object item : field.fragments()) {
                VariableDeclarationFragment fragment = (VariableDeclarationFragment) item;
                IVariableBinding binding = fragment.resolveBinding();
                bases.push(binding == null ? Optional.empty() : SymbolIds.field(binding));
                Expression initializer = fragment.getInitializer();
                if (initializer != null) {
                    initializer.accept(this);
                }
                bases.pop();
            }
            return false;
        }

        @Override
        public boolean visit(EnumConstantDeclaration node) {
            IVariableBinding binding = node.resolveVariable();
            bases.push(binding == null ? Optional.empty() : SymbolIds.field(binding));
            return true;
        }

        @Override
        public void endVisit(EnumConstantDeclaration node) {
            bases.pop();
        }

        @Override
        public boolean visit(LambdaExpression node) {
            Optional<String> base = bases.isEmpty() ? Optional.empty() : bases.peek();
            base.ifPresent(b -> ids.put(node, b + "$lambda" + counters.merge(b, 1, Integer::sum)));
            return true;
        }

        private Optional<String> currentType() {
            return types.isEmpty() ? Optional.empty() : types.peek();
        }
    }
}
