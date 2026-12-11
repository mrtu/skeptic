import { styleTags, tags as t } from '@lezer/highlight'
import { parser as java } from '@lezer/java'

/** Java, with the names a declaration introduces told apart, as GitHub colours them: methods, then types. */
export const parser = java.configure({
  props: [
    styleTags({
      'MethodDeclaration/Definition ConstructorDeclaration/Definition': t.function(
        t.definition(t.variableName),
      ),
      'ClassDeclaration/Definition InterfaceDeclaration/Definition EnumDeclaration/Definition RecordDeclaration/Definition AnnotationTypeDeclaration/Definition':
        t.definition(t.className),
      'MarkerAnnotation/Identifier Annotation/Identifier': t.annotation,
    }),
  ],
})
