package dev.joao.skeptic.spike.s1;

import org.eclipse.jdt.core.dom.*;

import java.util.*;

/**
 * Extracts declarations, references, and symbol information from JDT ASTs.
 * Generates symbol IDs in the format: fqn#method(paramErasures)
 */
public class BindingExtractor {

    // Symbol tracking
    private final Map<String, SymbolInfo> symbols = new LinkedHashMap<>();
    private final List<ReferenceInfo> references = new ArrayList<>();
    private final List<OverrideInfo> overrides = new ArrayList<>();

    // Statistics
    private int totalCallSites = 0;
    private int resolvedCallSites = 0;
    private int netspringReceiverCallSites = 0;
    private int resolvedNetspringReceiverCallSites = 0;

    // Unresolved call breakdown
    private int unresolvedCallsTotal = 0;
    private int unresolvedWithImmutablesReceiver = 0;
    private int unresolvedWithMissingClasspathReceiver = 0;
    private int unresolvedWithUnresolvedReceiver = 0;
    private int unresolvedImplicitThis = 0;
    private int unresolvedOther = 0;
    private final Map<String, Integer> unresolvedReceiverTypesByPackage = new HashMap<>();

    /**
     * Extracts information from a single compilation unit.
     */
    public void extractFromCompilationUnit(String sourceFilePath, CompilationUnit cu) {
        cu.accept(new ASTVisitor() {
            private String currentEnclosingSymbol = null;
            private final Deque<String> symbolStack = new ArrayDeque<>();

            @Override
            public boolean visit(TypeDeclaration node) {
                ITypeBinding binding = node.resolveBinding();
                if (binding != null) {
                    String symbolId = getSymbolId(binding);
                    registerSymbol(symbolId, "type", binding, sourceFilePath, node);
                    pushSymbol(symbolId);
                }
                return true;
            }

            @Override
            public void endVisit(TypeDeclaration node) {
                ITypeBinding binding = node.resolveBinding();
                if (binding != null) {
                    popSymbol();
                }
            }

            @Override
            public boolean visit(EnumDeclaration node) {
                ITypeBinding binding = node.resolveBinding();
                if (binding != null) {
                    String symbolId = getSymbolId(binding);
                    registerSymbol(symbolId, "enum", binding, sourceFilePath, node);
                    pushSymbol(symbolId);
                }
                return true;
            }

            @Override
            public void endVisit(EnumDeclaration node) {
                ITypeBinding binding = node.resolveBinding();
                if (binding != null) {
                    popSymbol();
                }
            }

            @Override
            public boolean visit(AnnotationTypeDeclaration node) {
                ITypeBinding binding = node.resolveBinding();
                if (binding != null) {
                    String symbolId = getSymbolId(binding);
                    registerSymbol(symbolId, "annotation", binding, sourceFilePath, node);
                    pushSymbol(symbolId);
                }
                return true;
            }

            @Override
            public void endVisit(AnnotationTypeDeclaration node) {
                ITypeBinding binding = node.resolveBinding();
                if (binding != null) {
                    popSymbol();
                }
            }

            @Override
            public boolean visit(MethodDeclaration node) {
                IMethodBinding binding = node.resolveBinding();
                if (binding != null) {
                    String symbolId = getSymbolId(binding);
                    registerSymbol(symbolId, "method", binding, sourceFilePath, node);
                    pushSymbol(symbolId);

                    // Track overrides
                    if (binding.getDeclaringClass() != null) {
                        for (IMethodBinding overridden : findOverriddenMethods(binding)) {
                            String overriddenId = getSymbolId(overridden);
                            overrides.add(new OverrideInfo(symbolId, overriddenId));
                        }
                    }
                }
                return true;
            }

            @Override
            public void endVisit(MethodDeclaration node) {
                IMethodBinding binding = node.resolveBinding();
                if (binding != null) {
                    popSymbol();
                }
            }

            @Override
            public boolean visit(FieldDeclaration node) {
                for (Object fragment : node.fragments()) {
                    if (fragment instanceof VariableDeclarationFragment) {
                        VariableDeclarationFragment vdf = (VariableDeclarationFragment) fragment;
                        IVariableBinding binding = vdf.resolveBinding();
                        if (binding != null) {
                            String symbolId = getSymbolId(binding);
                            registerSymbol(symbolId, "field", binding, sourceFilePath, node);
                        }
                    }
                }
                return true;
            }

            @Override
            public boolean visit(LambdaExpression node) {
                IMethodBinding binding = node.resolveMethodBinding();
                if (binding != null) {
                    String symbolId = getSymbolId(binding);
                    registerSymbol(symbolId, "lambda", binding, sourceFilePath, node);
                    pushSymbol(symbolId);
                }
                return true;
            }

            @Override
            public void endVisit(LambdaExpression node) {
                IMethodBinding binding = node.resolveMethodBinding();
                if (binding != null) {
                    popSymbol();
                }
            }

            @Override
            public boolean visit(MethodInvocation node) {
                totalCallSites++;
                IMethodBinding binding = node.resolveMethodBinding();
                String targetSymbolId = binding != null ? getSymbolId(binding) : null;

                if (binding != null) {
                    resolvedCallSites++;

                    // Check if receiver type is netspring-declared
                    ITypeBinding declaringClass = binding.getDeclaringClass();
                    if (declaringClass != null && isNetspringType(declaringClass)) {
                        netspringReceiverCallSites++;
                        resolvedNetspringReceiverCallSites++;
                    }
                } else {
                    // Unresolved call - categorize by cause
                    unresolvedCallsTotal++;
                    categorizeUnresolvedCall(node);
                }

                registerReference("call", targetSymbolId, currentEnclosingSymbol, sourceFilePath,
                    cu.getLineNumber(node.getStartPosition()), binding != null);

                return true;
            }

            @Override
            public boolean visit(ConstructorInvocation node) {
                totalCallSites++;
                IMethodBinding binding = node.resolveConstructorBinding();
                String targetSymbolId = binding != null ? getSymbolId(binding) : null;

                if (binding != null) {
                    resolvedCallSites++;
                    if (isNetspringType(binding.getDeclaringClass())) {
                        netspringReceiverCallSites++;
                        resolvedNetspringReceiverCallSites++;
                    }
                }

                registerReference("constructor-call", targetSymbolId, currentEnclosingSymbol, sourceFilePath,
                    cu.getLineNumber(node.getStartPosition()), binding != null);

                return true;
            }

            @Override
            public boolean visit(SuperConstructorInvocation node) {
                totalCallSites++;
                IMethodBinding binding = node.resolveConstructorBinding();
                String targetSymbolId = binding != null ? getSymbolId(binding) : null;

                if (binding != null) {
                    resolvedCallSites++;
                    if (isNetspringType(binding.getDeclaringClass())) {
                        netspringReceiverCallSites++;
                        resolvedNetspringReceiverCallSites++;
                    }
                }

                registerReference("super-constructor-call", targetSymbolId, currentEnclosingSymbol, sourceFilePath,
                    cu.getLineNumber(node.getStartPosition()), binding != null);

                return true;
            }

            @Override
            public boolean visit(ClassInstanceCreation node) {
                totalCallSites++;
                IMethodBinding binding = node.resolveConstructorBinding();
                String targetSymbolId = binding != null ? getSymbolId(binding) : null;

                if (binding != null) {
                    resolvedCallSites++;
                    ITypeBinding type = node.resolveTypeBinding();
                    if (type != null && isNetspringType(type)) {
                        netspringReceiverCallSites++;
                        resolvedNetspringReceiverCallSites++;
                    }
                }

                registerReference("new", targetSymbolId, currentEnclosingSymbol, sourceFilePath,
                    cu.getLineNumber(node.getStartPosition()), binding != null);

                return true;
            }

            @Override
            public boolean visit(FieldAccess node) {
                IVariableBinding binding = node.resolveFieldBinding();
                String targetSymbolId = binding != null ? getSymbolId(binding) : null;

                registerReference("field-access", targetSymbolId, currentEnclosingSymbol, sourceFilePath,
                    cu.getLineNumber(node.getStartPosition()), binding != null);

                return true;
            }

            public boolean visit(ExpressionMethodReference node) {
                IMethodBinding binding = node.resolveMethodBinding();
                String targetSymbolId = binding != null ? getSymbolId(binding) : null;

                registerReference("method-ref", targetSymbolId, currentEnclosingSymbol, sourceFilePath,
                    cu.getLineNumber(node.getStartPosition()), binding != null);

                return true;
            }

            private void pushSymbol(String symbolId) {
                symbolStack.push(symbolId);
                currentEnclosingSymbol = symbolId;
            }

            private void popSymbol() {
                symbolStack.pop();
                currentEnclosingSymbol = symbolStack.isEmpty() ? null : symbolStack.peek();
            }
        });
    }

    /**
     * Generates a symbol ID for a type binding.
     */
    private String getSymbolId(ITypeBinding binding) {
        if (binding == null) {
            return "?unresolved";
        }
        return binding.getQualifiedName().replace('.', '/');
    }

    /**
     * Generates a symbol ID for a method binding.
     * Format: fqn#method(paramErasures)
     */
    private String getSymbolId(IMethodBinding binding) {
        if (binding == null) {
            return "?unresolved";
        }

        ITypeBinding declaringClass = binding.getDeclaringClass();
        String className = declaringClass != null ? declaringClass.getQualifiedName() : "?";

        StringBuilder sb = new StringBuilder();
        sb.append(className);

        if (binding.isConstructor()) {
            sb.append("#<init>");
        } else {
            sb.append("#").append(binding.getName());
        }

        sb.append("(");
        ITypeBinding[] params = binding.getParameterTypes();
        for (int i = 0; i < params.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(params[i].getErasure().getQualifiedName());
        }
        sb.append(")");

        return sb.toString();
    }

    /**
     * Generates a symbol ID for a variable (field) binding.
     */
    private String getSymbolId(IVariableBinding binding) {
        if (binding == null) {
            return "?unresolved";
        }

        if (binding.isField()) {
            ITypeBinding declaringClass = binding.getDeclaringClass();
            String className = declaringClass != null ? declaringClass.getQualifiedName() : "?";
            return className + "#" + binding.getName();
        } else {
            return "?local:" + binding.getName();
        }
    }

    private boolean isNetspringType(ITypeBinding type) {
        if (type == null) {
            return false;
        }
        String qname = type.getQualifiedName();
        return qname != null && qname.startsWith("io.netspring.");
    }

    private void categorizeUnresolvedCall(MethodInvocation node) {
        Expression receiver = node.getExpression();

        if (receiver == null) {
            // Implicit this
            unresolvedImplicitThis++;
            return;
        }

        ITypeBinding receiverType = receiver.resolveTypeBinding();

        if (receiverType == null) {
            // Receiver type itself is unresolved
            unresolvedWithUnresolvedReceiver++;
            return;
        }

        String typeName = receiverType.getQualifiedName();

        if (typeName.startsWith("Immutable")) {
            // Immutables-generated type
            unresolvedWithImmutablesReceiver++;
            return;
        }

        if (receiverType.isFromSource()) {
            // Type is in source but call is unresolved - other cause
            unresolvedOther++;
        } else {
            // Type is from classpath
            String pkg = getPackage(typeName);
            unresolvedReceiverTypesByPackage.merge(pkg, 1, Integer::sum);

            // Could be missing from classpath if it's a netspring type
            if (typeName.startsWith("io.netspring.")) {
                unresolvedWithMissingClasspathReceiver++;
            } else {
                unresolvedOther++;
            }
        }
    }

    private String getPackage(String qualifiedName) {
        int lastDot = qualifiedName.lastIndexOf('.');
        return lastDot > 0 ? qualifiedName.substring(0, lastDot) : "(default)";
    }

    private List<IMethodBinding> findOverriddenMethods(IMethodBinding method) {
        List<IMethodBinding> overridden = new ArrayList<>();
        ITypeBinding declaringClass = method.getDeclaringClass();
        if (declaringClass == null) {
            return overridden;
        }

        // Check superclass
        ITypeBinding superclass = declaringClass.getSuperclass();
        if (superclass != null) {
            for (IMethodBinding m : superclass.getDeclaredMethods()) {
                if (method.overrides(m)) {
                    overridden.add(m);
                }
            }
        }

        // Check interfaces
        for (ITypeBinding iface : declaringClass.getInterfaces()) {
            for (IMethodBinding m : iface.getDeclaredMethods()) {
                if (method.overrides(m)) {
                    overridden.add(m);
                }
            }
        }

        return overridden;
    }

    private void registerSymbol(String symbolId, String kind, IBinding binding, String sourceFile, ASTNode node) {
        if (!symbols.containsKey(symbolId)) {
            symbols.put(symbolId, new SymbolInfo(symbolId, kind, sourceFile, node.getStartPosition()));
        }
    }

    private void registerReference(String kind, String targetSymbolId, String fromSymbol, String sourceFile, int line, boolean resolved) {
        references.add(new ReferenceInfo(kind, targetSymbolId, fromSymbol, sourceFile, line, resolved));
    }

    // Getters for statistics
    public int getTotalCallSites() {
        return totalCallSites;
    }

    public int getResolvedCallSites() {
        return resolvedCallSites;
    }

    public int getNetspringReceiverCallSites() {
        return netspringReceiverCallSites;
    }

    public int getResolvedNetspringReceiverCallSites() {
        return resolvedNetspringReceiverCallSites;
    }

    public double getOverallResolutionRate() {
        return totalCallSites > 0 ? (double) resolvedCallSites / totalCallSites : 0.0;
    }

    public double getNetspringReceiverResolutionRate() {
        return netspringReceiverCallSites > 0 ? (double) resolvedNetspringReceiverCallSites / netspringReceiverCallSites : 0.0;
    }

    // Unresolved call breakdown getters
    public int getUnresolvedCallsTotal() {
        return unresolvedCallsTotal;
    }

    public int getUnresolvedWithImmutablesReceiver() {
        return unresolvedWithImmutablesReceiver;
    }

    public int getUnresolvedWithMissingClasspathReceiver() {
        return unresolvedWithMissingClasspathReceiver;
    }

    public int getUnresolvedWithUnresolvedReceiver() {
        return unresolvedWithUnresolvedReceiver;
    }

    public int getUnresolvedImplicitThis() {
        return unresolvedImplicitThis;
    }

    public int getUnresolvedOther() {
        return unresolvedOther;
    }

    public Map<String, Integer> getUnresolvedReceiverTypesByPackage() {
        return unresolvedReceiverTypesByPackage;
    }

    // Calculate strict resolution rate: exclude only calls we can prove aren't netspring
    public double getStrictNetspringResolutionRate() {
        // Calls we can prove aren't netspring: library types in unresolved receiver types
        int provablyNonNetspring = unresolvedReceiverTypesByPackage.entrySet().stream()
            .filter(e -> !e.getKey().startsWith("io.netspring"))
            .mapToInt(Map.Entry::getValue)
            .sum();

        int netspringOrUnknown = resolvedNetspringReceiverCallSites +
            (unresolvedCallsTotal - provablyNonNetspring);

        return netspringOrUnknown > 0 ?
            (double) resolvedNetspringReceiverCallSites / netspringOrUnknown : 0.0;
    }

    // Calculate rate excluding Immutables
    public double getNetspringResolutionRateExcludingImmutables() {
        int netspringCallsExcludingImmutables = resolvedNetspringReceiverCallSites +
            (unresolvedCallsTotal - unresolvedWithImmutablesReceiver);

        return netspringCallsExcludingImmutables > 0 ?
            (double) resolvedNetspringReceiverCallSites / netspringCallsExcludingImmutables : 0.0;
    }

    public Map<String, SymbolInfo> getSymbols() {
        return symbols;
    }

    public List<ReferenceInfo> getReferences() {
        return references;
    }

    public List<OverrideInfo> getOverrides() {
        return overrides;
    }

    // Data classes
    public static class SymbolInfo {
        public final String id;
        public final String kind;
        public final String sourceFile;
        public final int position;

        public SymbolInfo(String id, String kind, String sourceFile, int position) {
            this.id = id;
            this.kind = kind;
            this.sourceFile = sourceFile;
            this.position = position;
        }
    }

    public static class ReferenceInfo {
        public final String kind;
        public final String targetSymbolId;
        public final String fromSymbol;
        public final String sourceFile;
        public final int line;
        public final boolean resolved;

        public ReferenceInfo(String kind, String targetSymbolId, String fromSymbol, String sourceFile, int line, boolean resolved) {
            this.kind = kind;
            this.targetSymbolId = targetSymbolId;
            this.fromSymbol = fromSymbol;
            this.sourceFile = sourceFile;
            this.line = line;
            this.resolved = resolved;
        }
    }

    public static class OverrideInfo {
        public final String symbolId;
        public final String overriddenSymbolId;

        public OverrideInfo(String symbolId, String overriddenSymbolId) {
            this.symbolId = symbolId;
            this.overriddenSymbolId = overriddenSymbolId;
        }
    }
}
