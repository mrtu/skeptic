import { styleTags, tags as t } from '@lezer/highlight'
import { parser as json } from '@lezer/json'

/** JSON, its keys coloured as GitHub does, apart from other property names. */
export const parser = json.configure({
  props: [styleTags({ PropertyName: t.constant(t.propertyName) })],
})
