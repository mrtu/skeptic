package dev.joao.skeptic.index.internal.extract;

import org.eclipse.jdt.core.dom.ArrayType;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.Name;
import org.eclipse.jdt.core.dom.NameQualifiedType;
import org.eclipse.jdt.core.dom.ParameterizedType;
import org.eclipse.jdt.core.dom.PrimitiveType;
import org.eclipse.jdt.core.dom.QualifiedName;
import org.eclipse.jdt.core.dom.QualifiedType;
import org.eclipse.jdt.core.dom.SimpleName;
import org.eclipse.jdt.core.dom.SimpleType;
import org.eclipse.jdt.core.dom.SingleVariableDeclaration;
import org.eclipse.jdt.core.dom.Type;

/**
 * Names for ids when JDT has no binding, built from type nodes and never from source text, so annotations, comments
 * and whitespace written inside a type never reach a symbol id (I-1).
 */
final class TypeNames {

    private TypeNames() {}

    /** The simple name of a type as written: {@code Missing} for {@code new @T x.y.Missing<String>()}. */
    static String simpleName(Type type) {
        return switch (type) {
            case SimpleType simple -> lastSegment(simple.getName());
            case QualifiedType qualified -> qualified.getName().getIdentifier();
            case NameQualifiedType qualified -> qualified.getName().getIdentifier();
            case ParameterizedType parameterized -> simpleName(parameterized.getType());
            case ArrayType array -> simpleName(array.getElementType());
            case PrimitiveType primitive -> primitive.getPrimitiveTypeCode().toString();
            default -> identifierCharacters(type.toString());
        };
    }

    /**
     * A parameter's type in a method id: its erasure from the type binding when there is one, as {@link SymbolIds}
     * writes it, or else the written name without type arguments and annotations, with {@code []} per dimension
     * and for varargs.
     */
    static String parameterErasure(SingleVariableDeclaration parameter) {
        String dimensions = "[]".repeat(parameter.getExtraDimensions() + (parameter.isVarargs() ? 1 : 0));
        ITypeBinding binding = parameter.getType().resolveBinding();
        if (binding != null && !binding.isRecovered()) {
            return SymbolIds.erasure(binding) + dimensions;
        }
        return writtenErasure(parameter.getType()) + dimensions;
    }

    private static String writtenErasure(Type type) {
        return switch (type) {
            case SimpleType simple -> simple.getName().getFullyQualifiedName();
            case QualifiedType qualified ->
                writtenErasure(qualified.getQualifier()) + "."
                        + qualified.getName().getIdentifier();
            case NameQualifiedType qualified ->
                qualified.getQualifier().getFullyQualifiedName() + "."
                        + qualified.getName().getIdentifier();
            case ParameterizedType parameterized -> writtenErasure(parameterized.getType());
            case ArrayType array -> writtenErasure(array.getElementType()) + "[]".repeat(array.getDimensions());
            case PrimitiveType primitive -> primitive.getPrimitiveTypeCode().toString();
            default -> identifierCharacters(type.toString());
        };
    }

    private static String lastSegment(Name name) {
        return switch (name) {
            case SimpleName simple -> simple.getIdentifier();
            case QualifiedName qualified -> qualified.getName().getIdentifier();
            default -> identifierCharacters(name.toString());
        };
    }

    /** A last resort for a type node with no name of its own: only the characters an id may hold. */
    private static String identifierCharacters(String written) {
        String kept = written.replaceAll("@[\\w.]+(\\([^)]*\\))?", "").replaceAll("[^\\w.$\\[\\]]", "");
        return kept.isEmpty() ? "?" : kept;
    }
}
