import { styleTags, tags as t } from '@lezer/highlight'
import { parser as yaml } from '@lezer/yaml'

/** YAML, its values coloured as strings, as GitHub does. Keys keep their own colour, the more specific rule. */
export const parser = yaml.configure({
  props: [styleTags({ 'Literal BlockLiteralContent': t.string })],
})
