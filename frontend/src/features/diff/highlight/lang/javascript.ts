import type { Parser } from '@lezer/common'
import { parser as javascript } from '@lezer/javascript'

const DIALECTS = { javascript: '', jsx: 'jsx', typescript: 'ts', tsx: 'jsx ts' } as const

/** JavaScript and TypeScript, with JSX where the extension says so. */
export function parserFor(language: keyof typeof DIALECTS): Parser {
  return javascript.configure({ dialect: DIALECTS[language] })
}
