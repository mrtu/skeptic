import { StandardSQL } from '@codemirror/lang-sql'

/** Standard SQL: the dialect-neutral grammar, as a diff does not say which database a file is for. */
export const parser = StandardSQL.language.parser
