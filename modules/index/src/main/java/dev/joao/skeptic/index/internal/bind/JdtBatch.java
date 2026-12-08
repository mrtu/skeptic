package dev.joao.skeptic.index.internal.bind;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.FileASTRequestor;

/**
 * One JDT batch bind (DESIGN §9.2, S1): every file in a single {@code createASTs} call, so types resolve across files
 * whatever their directory, with bindings, bindings recovery and statements recovery, against the classpath plus the
 * running JDK. Each unit goes to {@code onUnit} as soon as it is bound, and is dropped when it returns.
 */
public final class JdtBatch {

    private JdtBatch() {}

    /**
     * Binds {@code files} in one batch.
     *
     * @param files absolute source paths, read as UTF-8
     * @param classpath jars with a {@code .jar} name, or class directories
     * @param release the Java level, such as {@code 21}
     * @param onUnit called once per file with its path, as given, and its bound unit
     */
    public static void bind(
            List<Path> files, List<Path> classpath, String release, BiConsumer<String, CompilationUnit> onUnit) {
        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setResolveBindings(true);
        parser.setBindingsRecovery(true);
        parser.setStatementsRecovery(true);
        Map<String, String> options = JavaCore.getOptions();
        JavaCore.setComplianceOptions(release, options);
        parser.setCompilerOptions(options);
        parser.setEnvironment(
                classpath.stream().map(Path::toString).toArray(String[]::new), new String[0], new String[0], true);

        String[] paths = files.stream().map(Path::toString).toArray(String[]::new);
        String[] encodings = new String[paths.length];
        Arrays.fill(encodings, "UTF-8");
        parser.createASTs(
                paths,
                encodings,
                new String[0],
                new FileASTRequestor() {
                    @Override
                    public void acceptAST(String sourceFilePath, CompilationUnit ast) {
                        onUnit.accept(sourceFilePath, ast);
                    }
                },
                null);
    }
}
