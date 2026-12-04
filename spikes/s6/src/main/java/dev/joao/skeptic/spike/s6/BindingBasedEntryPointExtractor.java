package dev.joao.skeptic.spike.s6;

import dev.joao.skeptic.spike.s1.BindingExtractor;
import org.eclipse.jdt.core.dom.*;

import java.util.*;

/**
 * Extracts entry points from netspring using JDT binding resolution (not regex).
 * Reuses S1's binding infrastructure for accurate symbol resolution.
 */
public class BindingBasedEntryPointExtractor {

    private final BindingExtractor bindingExtractor;
    private final Map<String, List<EntryPoint>> entryPointsByKind = new LinkedHashMap<>();
    private final Map<String, String> graphqlFieldToFetcher = new LinkedHashMap<>();
    private final Map<String, List<String>> factoryToFields = new LinkedHashMap<>();

    public BindingBasedEntryPointExtractor(BindingExtractor bindingExtractor) {
        this.bindingExtractor = bindingExtractor;
    }

    /**
     * Extracts entry points from already-bound compilation units.
     * Call this during the binding pass via acceptAST callback.
     */
    public void extractFromCompilationUnit(String sourceFilePath, CompilationUnit cu) {
        cu.accept(new ASTVisitor() {
            private String currentClassName = null;
            private final Deque<ITypeBinding> typeStack = new ArrayDeque<>();

            @Override
            public boolean visit(TypeDeclaration node) {
                ITypeBinding binding = node.resolveBinding();
                if (binding != null) {
                    typeStack.push(binding);
                    currentClassName = binding.getQualifiedName();

                    // Check if this is a GraphQL wiring configurer
                    checkGraphQLWiringConfigurer(node, binding, sourceFilePath);

                    // Check if this is a REST controller
                    checkRestController(node, binding, sourceFilePath);

                    // Check if this is a servlet filter
                    checkServletFilter(node, binding, sourceFilePath);

                    // Check if this is an error handler
                    checkErrorHandler(node, binding, sourceFilePath);
                }
                return true;
            }

            @Override
            public void endVisit(TypeDeclaration node) {
                ITypeBinding binding = node.resolveBinding();
                if (binding != null && !typeStack.isEmpty()) {
                    typeStack.pop();
                }
            }

            @Override
            public boolean visit(MethodDeclaration node) {
                IMethodBinding binding = node.resolveBinding();
                if (binding != null) {
                    // Check for lifecycle callbacks
                    checkLifecycleCallback(node, binding, sourceFilePath);

                    // Check for main method
                    checkMainMethod(node, binding, sourceFilePath);

                    // Check for test method
                    checkTestMethod(node, binding, sourceFilePath);

                    // Check for Scheduled annotation
                    checkScheduledMethod(node, binding, sourceFilePath);
                }
                return true;
            }
        });

        // Check for Flyway migration by filename pattern
        if (sourceFilePath.matches(".*V\\d+__.*\\.java")) {
            String migrationName = sourceFilePath.substring(sourceFilePath.lastIndexOf('/') + 1, sourceFilePath.length() - 5);
            addEntryPoint("migration", new EntryPoint("migration", migrationName, sourceFilePath, "migrate", null));
        }
    }

    private void checkGraphQLWiringConfigurer(TypeDeclaration node, ITypeBinding binding, String sourceFile) {
        // Check if implements or extends GraphQLWiringConfigurer (can be via superclass)
        boolean isWiringConfigurer = implementsInterface(binding, "GraphQLWiringConfigurer");

        if (!isWiringConfigurer) {
            return;
        }

        // Find updateWiring method and extract dataFetcher calls
        for (MethodDeclaration method : node.getMethods()) {
            if ("updateWiring".equals(method.getName().getIdentifier())) {
                // Visit the method body to find dataFetcher registration calls
                method.accept(new ASTVisitor() {
                    @Override
                    public boolean visit(MethodInvocation invocation) {
                        extractDataFetcherCall(invocation, binding.getQualifiedName(), sourceFile);
                        return true;
                    }
                });
            }
        }
    }

    private void extractDataFetcherCall(MethodInvocation invocation, String className, String sourceFile) {
        String methodName = invocation.getName().getIdentifier();

        if (!"dataFetcher".equals(methodName)) {
            return;
        }

        // Parse: .dataFetcher("fieldName", expression)
        List<?> args = invocation.arguments();
        if (args.size() < 2) {
            return;
        }

        String fieldName = extractStringLiteral(args.get(0));
        if (fieldName == null) {
            return;
        }

        // Determine if Query/Mutation or type field by looking at parent context
        String graphqlType = extractGraphQLType(invocation);
        boolean isRootField = "Query".equals(graphqlType) || "Mutation".equals(graphqlType);

        String kind = isRootField ? "graphql-root-field" : "graphql-type-field";
        String display = graphqlType + "." + fieldName + " (in " + className + ")";

        // Extract fetcher expression
        Expression fetcherExpr = (Expression) args.get(1);
        String fetcherInfo = extractFetcherInfo(fetcherExpr);

        EntryPoint ep = new EntryPoint(kind, display, sourceFile, fieldName, fetcherInfo);

        // Check for factory pattern
        if (fetcherInfo != null && fetcherInfo.contains("(") && fetcherInfo.contains(".class)")) {
            factoryToFields.computeIfAbsent(fetcherInfo, k -> new ArrayList<>()).add(display);
        }

        addEntryPoint(kind, ep);
        graphqlFieldToFetcher.put(graphqlType + "." + fieldName, fetcherInfo);
    }

    private String extractGraphQLType(MethodInvocation dataFetcherCall) {
        // Walk up the AST to find the newTypeWiring call
        ASTNode parent = dataFetcherCall.getParent();
        while (parent != null) {
            if (parent instanceof MethodInvocation) {
                MethodInvocation parentInvoc = (MethodInvocation) parent;
                if ("newTypeWiring".equals(parentInvoc.getName().getIdentifier())) {
                    List<?> args = parentInvoc.arguments();
                    if (!args.isEmpty()) {
                        return extractStringLiteral(args.get(0));
                    }
                }
            }
            parent = parent.getParent();
        }
        return "?";
    }

    private String extractStringLiteral(Object expr) {
        if (expr instanceof StringLiteral) {
            return ((StringLiteral) expr).getLiteralValue();
        }
        return null;
    }

    private String extractFetcherInfo(Expression fetcherExpr) {
        // Try to extract: sync(this::method), async(this::method), factory.method(X.class), lambda, etc.
        if (fetcherExpr instanceof MethodInvocation) {
            MethodInvocation invoc = (MethodInvocation) fetcherExpr;
            String methodName = invoc.getName().getIdentifier();

            if ("sync".equals(methodName) || "async".equals(methodName)) {
                List<?> args = invoc.arguments();
                if (!args.isEmpty()) {
                    return methodName + "(" + args.get(0).toString() + ")";
                }
            }

            // Factory pattern: commonFetchers_.org(Experiment.class)
            return invoc.toString();
        }

        if (fetcherExpr instanceof MethodReference) {
            return fetcherExpr.toString();
        }

        if (fetcherExpr instanceof LambdaExpression) {
            return "lambda";
        }

        return fetcherExpr.toString();
    }

    private void checkRestController(TypeDeclaration node, ITypeBinding binding, String sourceFile) {
        boolean isRestController = hasAnnotation(binding, "RestController") ||
                                   hasAnnotation(binding, "Controller");

        if (!isRestController) {
            return;
        }

        // Extract mapping methods
        for (MethodDeclaration method : node.getMethods()) {
            IMethodBinding methodBinding = method.resolveBinding();
            if (methodBinding != null) {
                String mapping = getMappingAnnotation(methodBinding);
                if (mapping != null) {
                    String display = mapping + " (in " + binding.getName() + ")";
                    String symbolId = getSymbolId(methodBinding);
                    addEntryPoint("rest", new EntryPoint("rest", display, sourceFile, method.getName().getIdentifier(), symbolId));
                }
            }
        }
    }

    private void checkServletFilter(TypeDeclaration node, ITypeBinding binding, String sourceFile) {
        // Check if implements Filter or extends OncePerRequestFilter
        boolean isFilter = implementsInterface(binding, "jakarta.servlet.Filter") ||
                          extendsClass(binding, "OncePerRequestFilter");

        if (isFilter) {
            String display = binding.getName();
            addEntryPoint("filter", new EntryPoint("filter", display, sourceFile, "doFilter", binding.getQualifiedName()));
        }
    }

    private void checkErrorHandler(TypeDeclaration node, ITypeBinding binding, String sourceFile) {
        boolean isControllerAdvice = hasAnnotation(binding, "ControllerAdvice") ||
                                     hasAnnotation(binding, "RestControllerAdvice");

        if (!isControllerAdvice) {
            return;
        }

        // Find @ExceptionHandler methods
        for (MethodDeclaration method : node.getMethods()) {
            IMethodBinding methodBinding = method.resolveBinding();
            if (methodBinding != null && hasAnnotation(methodBinding, "ExceptionHandler")) {
                String display = binding.getName() + "#" + method.getName().getIdentifier();
                String symbolId = getSymbolId(methodBinding);
                addEntryPoint("error-handler", new EntryPoint("error-handler", display, sourceFile, method.getName().getIdentifier(), symbolId));
            }
        }
    }

    private void checkLifecycleCallback(MethodDeclaration node, IMethodBinding binding, String sourceFile) {
        if (hasAnnotation(binding, "PostConstruct") || hasAnnotation(binding, "PreDestroy")) {
            ITypeBinding declaringClass = binding.getDeclaringClass();
            String display = (declaringClass != null ? declaringClass.getName() : "?") + "#" + binding.getName();
            String symbolId = getSymbolId(binding);
            addEntryPoint("lifecycle", new EntryPoint("lifecycle", display, sourceFile, binding.getName(), symbolId));
        }
    }

    private void checkMainMethod(MethodDeclaration node, IMethodBinding binding, String sourceFile) {
        if ("main".equals(binding.getName()) &&
            Modifier.isStatic(binding.getModifiers()) &&
            Modifier.isPublic(binding.getModifiers())) {

            ITypeBinding declaringClass = binding.getDeclaringClass();
            String className = declaringClass != null ? declaringClass.getQualifiedName() : "?";
            String symbolId = getSymbolId(binding);
            addEntryPoint("main", new EntryPoint("main", className, sourceFile, "main", symbolId));
        }
    }

    private void checkTestMethod(MethodDeclaration node, IMethodBinding binding, String sourceFile) {
        if (hasAnnotation(binding, "Test")) {
            ITypeBinding declaringClass = binding.getDeclaringClass();
            String display = (declaringClass != null ? declaringClass.getName() : "?") + "#" + binding.getName();
            String symbolId = getSymbolId(binding);
            addEntryPoint("test", new EntryPoint("test", display, sourceFile, binding.getName(), symbolId));
        }
    }

    private void checkScheduledMethod(MethodDeclaration node, IMethodBinding binding, String sourceFile) {
        if (hasAnnotation(binding, "Scheduled")) {
            ITypeBinding declaringClass = binding.getDeclaringClass();
            String display = (declaringClass != null ? declaringClass.getName() : "?") + "#" + binding.getName();
            String symbolId = getSymbolId(binding);
            addEntryPoint("scheduled", new EntryPoint("scheduled", display, sourceFile, binding.getName(), symbolId));
        }
    }

    private boolean hasAnnotation(IBinding binding, String annotationName) {
        for (IAnnotationBinding ann : binding.getAnnotations()) {
            String annName = ann.getAnnotationType().getName();
            if (annName.equals(annotationName) || annName.endsWith("." + annotationName)) {
                return true;
            }
        }
        return false;
    }

    private boolean implementsInterface(ITypeBinding binding, String interfaceName) {
        if (binding == null) {
            return false;
        }

        for (ITypeBinding iface : binding.getInterfaces()) {
            if (iface.getQualifiedName().equals(interfaceName) ||
                iface.getQualifiedName().endsWith("." + interfaceName)) {
                return true;
            }
            // Check transitive interfaces
            if (implementsInterface(iface, interfaceName)) {
                return true;
            }
        }

        // Check superclass
        ITypeBinding superclass = binding.getSuperclass();
        if (superclass != null) {
            return implementsInterface(superclass, interfaceName);
        }

        return false;
    }

    private boolean extendsClass(ITypeBinding binding, String className) {
        if (binding == null) {
            return false;
        }

        ITypeBinding superclass = binding.getSuperclass();
        while (superclass != null) {
            if (superclass.getName().equals(className) ||
                superclass.getQualifiedName().endsWith("." + className)) {
                return true;
            }
            superclass = superclass.getSuperclass();
        }

        return false;
    }

    private String getMappingAnnotation(IMethodBinding binding) {
        for (IAnnotationBinding ann : binding.getAnnotations()) {
            String annName = ann.getAnnotationType().getName();
            if (annName.endsWith("Mapping")) {
                // Try to extract path value
                for (IMemberValuePairBinding pair : ann.getAllMemberValuePairs()) {
                    if ("value".equals(pair.getName()) || "path".equals(pair.getName())) {
                        Object value = pair.getValue();
                        if (value != null) {
                            return annName.replace("Mapping", "") + " " + value.toString();
                        }
                    }
                }
                return annName;
            }
        }
        return null;
    }

    private String getSymbolId(IMethodBinding binding) {
        if (binding == null) {
            return "?";
        }

        StringBuilder id = new StringBuilder();
        ITypeBinding declaringClass = binding.getDeclaringClass();
        if (declaringClass != null) {
            id.append(declaringClass.getQualifiedName());
        } else {
            id.append("?");
        }

        id.append("#").append(binding.getName()).append("(");

        ITypeBinding[] params = binding.getParameterTypes();
        for (int i = 0; i < params.length; i++) {
            if (i > 0) id.append(",");
            id.append(params[i].getErasure().getQualifiedName());
        }

        id.append(")");
        return id.toString();
    }

    private void addEntryPoint(String kind, EntryPoint ep) {
        entryPointsByKind.computeIfAbsent(kind, k -> new ArrayList<>()).add(ep);
    }

    public Map<String, List<EntryPoint>> getEntryPointsByKind() {
        return entryPointsByKind;
    }

    public Map<String, String> getGraphqlFieldToFetcher() {
        return graphqlFieldToFetcher;
    }

    public Map<String, List<String>> getFactoryToFields() {
        return factoryToFields;
    }

    public void reportCounts() {
        System.out.println("\n=== Entry Point Counts (Binding-Based) ===\n");

        int total = 0;
        for (Map.Entry<String, List<EntryPoint>> entry : entryPointsByKind.entrySet()) {
            int count = entry.getValue().size();
            total += count;
            System.out.println(String.format("%-25s: %4d", entry.getKey(), count));
        }

        System.out.println(String.format("%-25s: %4d", "TOTAL", total));
    }

    public static class EntryPoint {
        public final String kind;
        public final String display;
        public final String file;
        public final String method;
        public final String symbolId;  // For linking to call graph

        public EntryPoint(String kind, String display, String file, String method, String symbolId) {
            this.kind = kind;
            this.display = display;
            this.file = file;
            this.method = method;
            this.symbolId = symbolId;
        }

        @Override
        public String toString() {
            return kind + ": " + display + " (" + file + ")";
        }
    }
}
