package dev.joao.skeptic.index.internal.extract;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.NamePosition;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTVisitor;
import org.eclipse.jdt.core.dom.AbstractTypeDeclaration;
import org.eclipse.jdt.core.dom.Annotation;
import org.eclipse.jdt.core.dom.AnnotationTypeDeclaration;
import org.eclipse.jdt.core.dom.AnnotationTypeMemberDeclaration;
import org.eclipse.jdt.core.dom.AnonymousClassDeclaration;
import org.eclipse.jdt.core.dom.BodyDeclaration;
import org.eclipse.jdt.core.dom.ClassInstanceCreation;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.ConstructorInvocation;
import org.eclipse.jdt.core.dom.CreationReference;
import org.eclipse.jdt.core.dom.EnumConstantDeclaration;
import org.eclipse.jdt.core.dom.EnumDeclaration;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.ExpressionMethodReference;
import org.eclipse.jdt.core.dom.FieldDeclaration;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.IExtendedModifier;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.eclipse.jdt.core.dom.ImportDeclaration;
import org.eclipse.jdt.core.dom.Initializer;
import org.eclipse.jdt.core.dom.Javadoc;
import org.eclipse.jdt.core.dom.LambdaExpression;
import org.eclipse.jdt.core.dom.MethodDeclaration;
import org.eclipse.jdt.core.dom.MethodInvocation;
import org.eclipse.jdt.core.dom.MethodReference;
import org.eclipse.jdt.core.dom.Modifier;
import org.eclipse.jdt.core.dom.NameQualifiedType;
import org.eclipse.jdt.core.dom.PackageDeclaration;
import org.eclipse.jdt.core.dom.ParameterizedType;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.QualifiedType;
import org.eclipse.jdt.core.dom.RecordDeclaration;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.SimpleType;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.StructuralPropertyDescriptor;
import org.eclipse.jdt.core.dom.SuperConstructorInvocation;
import org.eclipse.jdt.core.dom.SuperMethodInvocation;
import org.eclipse.jdt.core.dom.SuperMethodReference;
import org.eclipse.jdt.core.dom.TypeDeclaration;
import org.eclipse.jdt.core.dom.TypeMethodReference;
import org.eclipse.jdt.core.dom.VariableDeclarationFragment;
import org.jspecify.annotations.Nullable;

/**
 * Extracts declarations, references, overrides and compile errors from one bound compilation unit (DESIGN §9.2), then
 * runs the registered {@link UnitVisitor}s. Every reference is attributed to the innermost enclosing symbol, so
 * references inside a lambda or an anonymous class belong to it, and the enclosing method gets a
 * {@link ReferenceKind#CONTAINS_LAMBDA} or {@link ReferenceKind#CONTAINS_CLASS} edge instead.
 *
 * <p>Lambdas are numbered {@code $lambda1}, {@code $lambda2} and so on in source order within their method, nested
 * lambdas included. Lambdas in an initializer block count within {@code Type#<clinit>} or {@code Type#<init>}.
 */
public final class FactExtractor {

    private final ResolutionStats stats;
    private final List<UnitVisitor> visitors;

    public FactExtractor(ResolutionStats stats, List<UnitVisitor> visitors) {
        this.stats = stats;
        this.visitors = List.copyOf(visitors);
    }

    public void extract(CompilationUnit unit, RepoPath path, String source, FactSink sink) {
        for (IProblem problem : unit.getProblems()) {
            if (problem.isError()) {
                sink.compileError(path, Math.max(1, problem.getSourceLineNumber()), problem.getMessage());
            }
        }
        unit.accept(new Extraction(unit, path, source, sink));
        UnitContext context = new UnitContext(unit, path, source, sink);
        for (UnitVisitor visitor : visitors) {
            visitor.visit(context);
        }
    }

    /**
     * A symbol that references are attributed to.
     *
     * @param id the symbol's id. An initializer block borrows its type's
     * @param lambdaBase the id lambdas inside it are numbered under
     * @param type the innermost type, for implicit {@code this} receivers
     * @param node the declaration that pushed the frame, popped by its {@code endVisit}
     */
    private record Frame(
            ASTNode node,
            String id,
            String lambdaBase,
            @Nullable ITypeBinding type) {}

    private final class Extraction extends ASTVisitor {
        private final CompilationUnit unit;
        private final RepoPath path;
        private final String source;
        private final FactSink sink;
        private final String packagePrefix;
        private final Deque<Frame> frames = new ArrayDeque<>();
        private final Map<String, Integer> lambdaCounters = new HashMap<>();

        Extraction(CompilationUnit unit, RepoPath path, String source, FactSink sink) {
            super(false);
            this.unit = unit;
            this.path = path;
            this.source = source;
            this.sink = sink;
            PackageDeclaration pkg = unit.getPackage();
            this.packagePrefix = pkg == null ? "" : pkg.getName().getFullyQualifiedName() + ".";
        }

        // Declarations

        @Override
        public boolean visit(PackageDeclaration node) {
            return false;
        }

        @Override
        public boolean visit(ImportDeclaration node) {
            return false;
        }

        @Override
        public boolean visit(TypeDeclaration node) {
            enterType(node, node.isInterface() ? SymbolKind.INTERFACE : SymbolKind.CLASS);
            return true;
        }

        @Override
        public void endVisit(TypeDeclaration node) {
            leave(node);
        }

        @Override
        public boolean visit(EnumDeclaration node) {
            enterType(node, SymbolKind.ENUM);
            return true;
        }

        @Override
        public void endVisit(EnumDeclaration node) {
            leave(node);
        }

        @Override
        public boolean visit(AnnotationTypeDeclaration node) {
            enterType(node, SymbolKind.ANNOTATION);
            return true;
        }

        @Override
        public void endVisit(AnnotationTypeDeclaration node) {
            leave(node);
        }

        @Override
        public boolean visit(RecordDeclaration node) {
            String typeId = enterType(node, SymbolKind.RECORD);
            for (Object component : node.recordComponents()) {
                SingleVariableDeclaration variable = (SingleVariableDeclaration) component;
                declare(
                        typeId + "#" + variable.getName().getIdentifier(),
                        SymbolKind.FIELD,
                        variable.getName().getIdentifier(),
                        collapse(variable.toString()),
                        Optional.empty(),
                        variable,
                        variable.getName(),
                        variable.modifiers(),
                        Optional.of(typeId));
            }
            return true;
        }

        @Override
        public void endVisit(RecordDeclaration node) {
            leave(node);
        }

        private String enterType(AbstractTypeDeclaration node, SymbolKind kind) {
            ITypeBinding binding = node.resolveBinding();
            String name = node.getName().getIdentifier();
            String id = Optional.ofNullable(binding).flatMap(SymbolIds::type).orElseGet(() -> fallbackTypeId(name));
            Optional<String> enclosing = enclosingId();
            if (!frames.isEmpty() && node.isLocalTypeDeclaration()) {
                containsClass(node.getName(), id);
            }
            declare(
                    id,
                    kind,
                    name,
                    typeSignature(node, kind),
                    javadoc(node),
                    node,
                    node.getName(),
                    node.modifiers(),
                    enclosing);
            frames.push(new Frame(node, id, id + "#<init>", binding));
            return id;
        }

        private String fallbackTypeId(String name) {
            Frame outer = frames.peek();
            return outer == null ? packagePrefix + name : outer.id() + "$" + name;
        }

        @Override
        public boolean visit(AnonymousClassDeclaration node) {
            ITypeBinding binding = node.resolveBinding();
            Frame outer = frames.peek();
            if (outer == null) {
                return false;
            }
            String id = Optional.ofNullable(binding)
                    .flatMap(SymbolIds::type)
                    .orElseGet(() -> outer.id() + "$anonymous" + node.getStartPosition());
            ASTNode whole = node.getParent() instanceof ClassInstanceCreation creation ? creation : node;
            ASTNode nameNode = whole instanceof ClassInstanceCreation creation ? creation.getType() : node;
            containsClass(whole, id);
            String signature = whole instanceof ClassInstanceCreation creation
                    ? "new " + creation.getType() + "() {...}"
                    : "{...}";
            declare(
                    id,
                    SymbolKind.ANONYMOUS_CLASS,
                    "",
                    signature,
                    Optional.empty(),
                    whole,
                    nameNode,
                    List.of(),
                    Optional.of(outer.id()));
            frames.push(new Frame(node, id, id + "#<init>", binding));
            return true;
        }

        @Override
        public void endVisit(AnonymousClassDeclaration node) {
            leave(node);
        }

        @Override
        public boolean visit(MethodDeclaration node) {
            Frame owner = frames.peek();
            if (owner == null) {
                return false;
            }
            IMethodBinding binding = node.resolveBinding();
            String id = Optional.ofNullable(binding)
                    .flatMap(SymbolIds::method)
                    .orElseGet(() -> fallbackMethodId(owner.id(), node));
            SymbolKind kind = node.isConstructor() ? SymbolKind.CONSTRUCTOR : SymbolKind.METHOD;
            String name = node.isConstructor() ? "<init>" : node.getName().getIdentifier();
            declare(
                    id,
                    kind,
                    name,
                    methodSignature(node),
                    javadoc(node),
                    node,
                    node.getName(),
                    node.modifiers(),
                    Optional.of(owner.id()));
            if (binding != null && !node.isConstructor()) {
                for (String overridden : Overrides.directlyOverridden(binding)) {
                    sink.override(SymbolId.of(id), SymbolId.of(overridden));
                }
            }
            frames.push(new Frame(node, id, id, owner.type()));
            return true;
        }

        @Override
        public void endVisit(MethodDeclaration node) {
            leave(node);
        }

        private String fallbackMethodId(String typeId, MethodDeclaration node) {
            String name = node.isConstructor()
                    ? SymbolIds.simpleTypeName(typeId)
                    : node.getName().getIdentifier();
            String parameters = ((List<?>) node.parameters())
                    .stream()
                            .map(p -> erasedSource((SingleVariableDeclaration) p))
                            .collect(Collectors.joining(","));
            return typeId + "#" + name + "(" + parameters + ")";
        }

        @Override
        public boolean visit(AnnotationTypeMemberDeclaration node) {
            Frame owner = frames.peek();
            if (owner == null) {
                return false;
            }
            String name = node.getName().getIdentifier();
            String id = owner.id() + "#" + name + "()";
            declare(
                    id,
                    SymbolKind.METHOD,
                    name,
                    collapse(node.getType() + " " + name + "()"),
                    javadoc(node),
                    node,
                    node.getName(),
                    node.modifiers(),
                    Optional.of(owner.id()));
            frames.push(new Frame(node, id, id, owner.type()));
            return true;
        }

        @Override
        public void endVisit(AnnotationTypeMemberDeclaration node) {
            leave(node);
        }

        @Override
        public boolean visit(Initializer node) {
            Frame owner = frames.peek();
            if (owner == null) {
                return false;
            }
            boolean isStatic = Modifier.isStatic(node.getModifiers());
            frames.push(new Frame(node, owner.id(), owner.id() + (isStatic ? "#<clinit>" : "#<init>"), owner.type()));
            return true;
        }

        @Override
        public void endVisit(Initializer node) {
            leave(node);
        }

        /**
         * Each fragment is its own field symbol, and its annotations, type and initializer are visited inside it, so
         * {@code Supplier<String> NAME = () -> ...} attributes the type use and the lambda to {@code NAME}.
         */
        @Override
        public boolean visit(FieldDeclaration field) {
            Frame owner = frames.peek();
            if (owner == null) {
                return false;
            }
            for (Object item : field.fragments()) {
                VariableDeclarationFragment fragment = (VariableDeclarationFragment) item;
                String name = fragment.getName().getIdentifier();
                IVariableBinding binding = fragment.resolveBinding();
                String id =
                        Optional.ofNullable(binding).flatMap(SymbolIds::field).orElseGet(() -> owner.id() + "#" + name);
                String signature = collapse(keywords(field.modifiers()) + field.getType() + " " + name);
                declare(
                        id,
                        SymbolKind.FIELD,
                        name,
                        signature,
                        javadoc(field),
                        field,
                        fragment.getName(),
                        field.modifiers(),
                        Optional.of(owner.id()));
                frames.push(new Frame(fragment, id, id, owner.type()));
                for (Object modifier : field.modifiers()) {
                    ((ASTNode) modifier).accept(this);
                }
                field.getType().accept(this);
                Expression initializer = fragment.getInitializer();
                if (initializer != null) {
                    initializer.accept(this);
                }
                leave(fragment);
            }
            return false;
        }

        @Override
        public boolean visit(EnumConstantDeclaration node) {
            Frame owner = frames.peek();
            if (owner == null) {
                return false;
            }
            String name = node.getName().getIdentifier();
            String id = Optional.ofNullable(node.resolveVariable())
                    .flatMap(SymbolIds::field)
                    .orElseGet(() -> owner.id() + "#" + name);
            declare(
                    id,
                    SymbolKind.FIELD,
                    name,
                    name,
                    javadoc(node),
                    node,
                    node.getName(),
                    node.modifiers(),
                    Optional.of(owner.id()));
            frames.push(new Frame(node, id, id, owner.type()));
            IMethodBinding constructor = node.resolveConstructorBinding();
            if (constructor != null) {
                SymbolIds.method(constructor)
                        .ifPresent(target ->
                                reference(target, ReferenceKind.CONSTRUCTOR_CALL, node.getName(), Confidence.RESOLVED));
            }
            return true;
        }

        @Override
        public void endVisit(EnumConstantDeclaration node) {
            leave(node);
        }

        @Override
        public boolean visit(LambdaExpression node) {
            Frame outer = frames.peek();
            if (outer == null) {
                return false;
            }
            int n = lambdaCounters.merge(outer.lambdaBase(), 1, Integer::sum);
            String id = outer.lambdaBase() + "$lambda" + n;
            int arrow = arrowOffset(node);
            ReferenceFact contains =
                    referenceAt(outer.id(), id, ReferenceKind.CONTAINS_LAMBDA, arrow, 2, Confidence.RESOLVED);
            sink.reference(contains);
            String signature = collapse(source.substring(node.getStartPosition(), arrow + 2));
            declare(
                    id,
                    SymbolKind.LAMBDA,
                    "lambda" + n,
                    signature,
                    Optional.empty(),
                    node,
                    node,
                    List.of(),
                    Optional.of(outer.id()));
            frames.push(new Frame(node, id, outer.lambdaBase(), outer.type()));
            return true;
        }

        @Override
        public void endVisit(LambdaExpression node) {
            leave(node);
        }

        private int arrowOffset(LambdaExpression node) {
            int from = node.getStartPosition();
            int to = node.getBody().getStartPosition();
            int arrow = source.lastIndexOf("->", to);
            return arrow >= from ? arrow : from;
        }

        // References

        @Override
        public boolean visit(MethodInvocation node) {
            IMethodBinding binding = node.resolveMethodBinding();
            Expression receiver = node.getExpression();
            call(
                    binding,
                    node.getName(),
                    node.arguments().size(),
                    receiver == null ? null : receiver.resolveTypeBinding(),
                    receiver == null);
            return true;
        }

        @Override
        public boolean visit(SuperMethodInvocation node) {
            Frame frame = frames.peek();
            ITypeBinding type = frame == null ? null : frame.type();
            call(
                    node.resolveMethodBinding(),
                    node.getName(),
                    node.arguments().size(),
                    type == null ? null : type.getSuperclass(),
                    false);
            return true;
        }

        private void call(
                @Nullable IMethodBinding binding,
                SimpleName name,
                int arguments,
                @Nullable ITypeBinding receiverType,
                boolean implicitThis) {
            Optional<String> target = resolved(binding).flatMap(SymbolIds::method);
            if (target.isPresent() && binding != null) {
                stats.resolved(isOwn(binding.getDeclaringClass()));
                reference(target.get(), ReferenceKind.CALL, name, Confidence.RESOLVED);
                return;
            }
            ITypeBinding receiver = receiverType;
            if (implicitThis) {
                Frame frame = frames.peek();
                receiver = frame == null ? null : frame.type();
            }
            if (receiver == null || receiver.isRecovered()) {
                stats.unresolved(ResolutionStats.UNKNOWN_RECEIVER, false);
            } else {
                ITypeBinding erased = receiver.getErasure();
                String pkg =
                        erased.getPackage() == null ? "" : erased.getPackage().getName();
                stats.unresolved(pkg.isEmpty() ? ResolutionStats.UNKNOWN_RECEIVER : pkg, !erased.isFromSource());
            }
            reference(SymbolIds.unresolved(name.getIdentifier(), arguments), ReferenceKind.CALL, name, Confidence.NAME);
        }

        @Override
        public boolean visit(ClassInstanceCreation node) {
            IMethodBinding binding = node.resolveConstructorBinding();
            ITypeBinding created = node.getType().resolveBinding();
            int start = node.getStartPosition();
            int length = node.getType().getStartPosition() + node.getType().getLength() - start;
            AnonymousClassDeclaration body = node.getAnonymousClassDeclaration();
            if (body != null) {
                // The anonymous class's own constructor only forwards to its superclass's
                if (created != null && !created.isRecovered() && !created.isInterface() && binding != null) {
                    Optional<String> superclass = SymbolIds.type(created);
                    if (superclass.isPresent()) {
                        String target = superclass.get() + "#" + SymbolIds.simpleTypeName(superclass.get()) + "("
                                + parameterErasures(binding) + ")";
                        stats.resolved(isOwn(created));
                        sink.reference(referenceAt(
                                currentId(),
                                target,
                                ReferenceKind.CONSTRUCTOR_CALL,
                                start,
                                length,
                                Confidence.RESOLVED));
                    }
                }
                return true;
            }
            Optional<String> target = resolved(binding).flatMap(SymbolIds::method);
            if (target.isPresent() && binding != null) {
                stats.resolved(isOwn(binding.getDeclaringClass()));
                sink.reference(referenceAt(
                        currentId(), target.get(), ReferenceKind.CONSTRUCTOR_CALL, start, length, Confidence.RESOLVED));
            } else {
                boolean library = created != null && !created.isRecovered() && !created.isFromSource();
                String pkg = created == null || created.isRecovered() || created.getPackage() == null
                        ? ResolutionStats.UNKNOWN_RECEIVER
                        : created.getPackage().getName();
                stats.unresolved(pkg, library);
                String typeName = typeNameOf(node);
                sink.reference(referenceAt(
                        currentId(),
                        SymbolIds.unresolved(typeName, node.arguments().size()),
                        ReferenceKind.CONSTRUCTOR_CALL,
                        start,
                        length,
                        Confidence.NAME));
            }
            return true;
        }

        private String typeNameOf(ClassInstanceCreation node) {
            String written = node.getType().toString();
            int generic = written.indexOf('<');
            String raw = generic < 0 ? written : written.substring(0, generic);
            return raw.substring(raw.lastIndexOf('.') + 1);
        }

        @Override
        public boolean visit(ConstructorInvocation node) {
            constructorCall(node.resolveConstructorBinding(), node);
            return true;
        }

        @Override
        public boolean visit(SuperConstructorInvocation node) {
            constructorCall(node.resolveConstructorBinding(), node);
            return true;
        }

        private void constructorCall(@Nullable IMethodBinding binding, ASTNode node) {
            Optional<String> target = resolved(binding).flatMap(SymbolIds::method);
            if (target.isPresent() && binding != null) {
                stats.resolved(isOwn(binding.getDeclaringClass()));
                reference(target.get(), ReferenceKind.CONSTRUCTOR_CALL, node, Confidence.RESOLVED);
            } else {
                stats.unresolved(ResolutionStats.UNKNOWN_RECEIVER, false);
            }
        }

        @Override
        public boolean visit(ExpressionMethodReference node) {
            return methodReference(node);
        }

        @Override
        public boolean visit(TypeMethodReference node) {
            return methodReference(node);
        }

        @Override
        public boolean visit(SuperMethodReference node) {
            return methodReference(node);
        }

        @Override
        public boolean visit(CreationReference node) {
            return methodReference(node);
        }

        private boolean methodReference(MethodReference node) {
            // An unresolved method reference has no reliable name or arity, so it is left out
            resolved(node.resolveMethodBinding())
                    .flatMap(SymbolIds::method)
                    .ifPresent(target -> reference(target, ReferenceKind.METHOD_REF, node, Confidence.RESOLVED));
            return true;
        }

        @Override
        public boolean visit(SimpleName node) {
            if (frames.isEmpty() || node.isDeclaration()) {
                return false;
            }
            IBinding binding = node.resolveBinding();
            if (binding instanceof IVariableBinding variable && variable.isField() && !variable.isRecovered()) {
                SymbolIds.field(variable)
                        .ifPresent(target -> reference(target, ReferenceKind.FIELD_ACCESS, node, Confidence.RESOLVED));
            } else if (binding instanceof ITypeBinding type
                    && !type.isRecovered()
                    && !type.isTypeVariable()
                    && !isConstructedTypeName(node)) {
                SymbolIds.type(type)
                        .filter(id -> !type.isPrimitive())
                        .ifPresent(target -> reference(target, ReferenceKind.TYPE_USE, node, Confidence.RESOLVED));
            }
            return false;
        }

        // Helpers

        @SuppressWarnings("ReferenceEquality") // the very node that pushed the frame
        private void leave(ASTNode node) {
            Frame top = frames.peek();
            if (top != null && top.node() == node) {
                frames.pop();
            }
        }

        private Optional<IMethodBinding> resolved(@Nullable IMethodBinding binding) {
            if (binding == null || binding.isRecovered()) {
                return Optional.empty();
            }
            ITypeBinding owner = binding.getDeclaringClass();
            return owner == null || owner.isRecovered() ? Optional.empty() : Optional.of(binding);
        }

        private boolean isOwn(@Nullable ITypeBinding type) {
            return type != null && type.getErasure().isFromSource();
        }

        private String currentId() {
            Frame frame = frames.peek();
            return frame == null ? path.value() : frame.id();
        }

        private Optional<String> enclosingId() {
            Frame frame = frames.peek();
            return frame == null ? Optional.empty() : Optional.of(frame.id());
        }

        private void containsClass(ASTNode at, String classId) {
            Frame outer = frames.peek();
            if (outer != null) {
                int start = at.getStartPosition();
                int length = at instanceof ClassInstanceCreation ? "new".length() : at.getLength();
                sink.reference(referenceAt(
                        outer.id(), classId, ReferenceKind.CONTAINS_CLASS, start, length, Confidence.RESOLVED));
            }
        }

        private void reference(String target, ReferenceKind kind, ASTNode at, Confidence confidence) {
            if (frames.isEmpty()) {
                return;
            }
            sink.reference(referenceAt(currentId(), target, kind, at.getStartPosition(), at.getLength(), confidence));
        }

        private ReferenceFact referenceAt(
                String from, String target, ReferenceKind kind, int start, int length, Confidence confidence) {
            int end = start + Math.max(1, length);
            return new ReferenceFact(
                    SymbolId.of(from),
                    SymbolId.of(target),
                    kind,
                    path,
                    line(start),
                    column(start),
                    line(end - 1),
                    column(end - 1) + 1,
                    confidence);
        }

        private void declare(
                String id,
                SymbolKind kind,
                String name,
                String signature,
                Optional<String> javadoc,
                ASTNode node,
                ASTNode nameNode,
                List<?> modifiers,
                Optional<String> enclosing) {
            int start = node.getStartPosition();
            int end = start + Math.max(1, node.getLength());
            int nameStart = nameNode.getStartPosition();
            int nameEnd = nameStart + Math.max(1, nameNode.getLength());
            int nameLine = line(nameStart);
            int nameEndColumn = line(nameEnd - 1) == nameLine ? column(nameEnd - 1) + 1 : column(nameStart) + 1;
            SymbolFact fact = new SymbolFact(
                    SymbolId.of(id),
                    kind,
                    name,
                    signature,
                    javadoc,
                    new SourceLocation(path, LineRange.of(line(start), Math.max(line(start), line(end - 1)))),
                    new NamePosition(nameLine, column(nameStart), nameEndColumn),
                    enclosing.map(SymbolId::of),
                    modifierKeywords(modifiers),
                    annotations(modifiers));
            sink.symbol(fact, column(start), column(end - 1) + 1);
        }

        private int line(int offset) {
            return Math.max(1, unit.getLineNumber(offset));
        }

        private int column(int offset) {
            return Math.max(0, unit.getColumnNumber(offset)) + 1;
        }

        private Optional<String> javadoc(BodyDeclaration node) {
            Javadoc doc = node.getJavadoc();
            if (doc == null) {
                return Optional.empty();
            }
            int start = doc.getStartPosition();
            int end = start + doc.getLength();
            return start >= 0 && end <= source.length() ? Optional.of(source.substring(start, end)) : Optional.empty();
        }

        private String typeSignature(AbstractTypeDeclaration node, SymbolKind kind) {
            String keyword = switch (kind) {
                case INTERFACE -> "interface";
                case ENUM -> "enum";
                case RECORD -> "record";
                case ANNOTATION -> "@interface";
                default -> "class";
            };
            String typeParameters = node instanceof TypeDeclaration type
                            && !type.typeParameters().isEmpty()
                    ? typeParameters(type.typeParameters())
                    : "";
            return collapse(
                    keywords(node.modifiers()) + keyword + " " + node.getName().getIdentifier() + typeParameters);
        }

        private String methodSignature(MethodDeclaration node) {
            StringBuilder signature = new StringBuilder(keywords(node.modifiers()));
            if (!node.typeParameters().isEmpty()) {
                signature.append(typeParameters(node.typeParameters())).append(' ');
            }
            if (!node.isConstructor() && node.getReturnType2() != null) {
                signature.append(node.getReturnType2()).append(' ');
            }
            signature.append(node.getName().getIdentifier()).append('(');
            signature.append(((List<?>) node.parameters())
                    .stream()
                            .map(p -> parameterSource((SingleVariableDeclaration) p))
                            .collect(Collectors.joining(", ")));
            return collapse(signature.append(')').toString());
        }

        private String parameterSource(SingleVariableDeclaration parameter) {
            return parameter.getType() + (parameter.isVarargs() ? "..." : "") + " " + parameter.getName();
        }

        private boolean isConstructedTypeName(SimpleName name) {
            ASTNode node = name;
            while (true) {
                StructuralPropertyDescriptor location = node.getLocationInParent();
                if (location == SimpleType.NAME_PROPERTY
                        || location == QualifiedName.NAME_PROPERTY
                        || location == ParameterizedType.TYPE_PROPERTY
                        || location == QualifiedType.NAME_PROPERTY
                        || location == NameQualifiedType.NAME_PROPERTY) {
                    node = node.getParent();
                    continue;
                }
                return location == ClassInstanceCreation.TYPE_PROPERTY;
            }
        }
    }

    private static String parameterErasures(IMethodBinding binding) {
        ITypeBinding[] parameters = binding.getMethodDeclaration().getParameterTypes();
        List<String> erasures = new ArrayList<>(parameters.length);
        for (ITypeBinding parameter : parameters) {
            erasures.add(SymbolIds.erasure(parameter));
        }
        return String.join(",", erasures);
    }

    private static String erasedSource(SingleVariableDeclaration parameter) {
        String written = parameter.getType().toString();
        String raw = written.replaceAll("<.*>", "");
        return raw + (parameter.isVarargs() ? "[]" : "");
    }

    private static String typeParameters(List<?> parameters) {
        List<String> written = new ArrayList<>();
        for (Object parameter : parameters) {
            written.add(parameter.toString());
        }
        return "<" + String.join(", ", written) + ">";
    }

    private static String keywords(List<?> modifiers) {
        StringBuilder keywords = new StringBuilder();
        for (Object modifier : modifiers) {
            if (modifier instanceof Modifier keyword) {
                keywords.append(keyword.getKeyword()).append(' ');
            }
        }
        return keywords.toString();
    }

    private static Set<String> modifierKeywords(List<?> modifiers) {
        Set<String> keywords = new LinkedHashSet<>();
        for (Object modifier : modifiers) {
            if (modifier instanceof Modifier keyword) {
                keywords.add(keyword.getKeyword().toString());
            }
        }
        return keywords;
    }

    private static List<String> annotations(List<?> modifiers) {
        List<String> names = new ArrayList<>();
        for (Object modifier : modifiers) {
            if (modifier instanceof IExtendedModifier extended && extended.isAnnotation()) {
                Annotation annotation = (Annotation) modifier;
                ITypeBinding type = annotation.resolveTypeBinding();
                names.add(
                        type != null && !type.isRecovered()
                                ? type.getQualifiedName()
                                : annotation.getTypeName().getFullyQualifiedName());
            }
        }
        return names;
    }

    private static String collapse(String text) {
        return text.replaceAll("\\s+", " ").strip();
    }
}
