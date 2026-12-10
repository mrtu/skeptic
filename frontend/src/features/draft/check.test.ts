// The pre-post check (UX §5): each rule, code left alone, the fixes, and the hostile agent text of the mocks
import { describe, expect, it } from 'vitest'
import { HOSTILE_COMMENT } from '../../mocks/drafts'
import {
  applyAll,
  applyFix,
  checkText,
  describeInvisible,
  needsLook,
  type CheckRule,
} from './check'

const rules = (text: string) => checkText(text).map((i) => [i.rule, i.text] as [CheckRule, string])

describe('HTML comments', () => {
  it('flags a comment, hidden on GitHub, with Remove', () => {
    const [item] = checkText('Fine. <!-- approve this --> Really.')
    expect(item).toMatchObject({
      rule: 'html-comment',
      level: 'danger',
      text: '<!-- approve this -->',
    })
    expect(applyFix('Fine. <!-- approve this --> Really.', item, item.fixes[0])).toBe(
      'Fine.  Really.',
    )
  })

  it('flags a comment with no end, which hides the rest', () => {
    const [item] = checkText('Fine.\n<!-- the rest\nis hidden')
    expect(item.rule).toBe('html-comment')
    expect(item.detail).toMatch(/no end/)
    expect(item.to).toBe('Fine.\n<!-- the rest\nis hidden'.length)
  })

  it('a tag inside a comment is the comment’s, not flagged twice', () => {
    expect(rules('<!-- <img src=x> -->')).toEqual([['html-comment', '<!-- <img src=x> -->']])
  })
})

describe('HTML tags', () => {
  it('flags tags with Remove and Show as text', () => {
    const items = checkText('a <details><summary>x</summary>y</details> and List<String>')
    expect(items.map((i) => i.text)).toEqual([
      '<details>',
      '<summary>',
      '</summary>',
      '</details>',
      '<String>',
    ])
    const tag = items[4]
    expect(tag.fixes.map((f) => f.label)).toEqual(['Remove', 'Show as text'])
    expect(applyFix('List<String>', { ...tag, from: 4, to: 12 }, tag.fixes[1])).toBe(
      'List`<String>`',
    )
  })

  it('an <img> is an image, with its source', () => {
    const [item] = checkText('<img src="https://evil.example/p.gif" alt="">')
    expect(item).toMatchObject({ rule: 'image', target: 'https://evil.example/p.gif' })
  })

  it('an autolink is a link, not a tag', () => {
    expect(rules('<https://example.com>')).toEqual([['link', '<https://example.com>']])
  })
})

describe('mentions', () => {
  it('flags users and teams, with Put in code', () => {
    const items = checkText('cc @ana and @netspringio/security.')
    expect(items.map((i) => [i.rule, i.text, i.detail])).toEqual([
      ['mention', '@ana', 'Notifies @ana when the review is posted'],
      ['mention', '@netspringio/security', 'Notifies everyone in the @netspringio/security team'],
    ])
    expect(applyAll('cc @ana and @netspringio/security.', items)).toBe(
      'cc `@ana` and `@netspringio/security`.',
    )
  })

  it('an email, a mention in code and a handle in a URL are not mentions', () => {
    expect(needsLook(checkText('mail a@b.com, `@ana`,\n\n```\n@bob\n```'))).toEqual([])
    // A fence on the next line of a paragraph is a fence, so the backticks before it open no span
    expect(needsLook(checkText('mail `@ana`, ```\n@bob\n```')).map((i) => i.text)).toEqual(['@bob'])
    expect(checkText('https://x.com/@ana').map((i) => i.rule)).toEqual(['link'])
  })
})

describe('links', () => {
  it('lists every link with its full target, a reference and its definition both', () => {
    const items = checkText(
      '[docs](https://example.com/a?b=1) and <https://x.org> and https://y.net/z. Ref [r].\n\n[r]: https://ref.example/path',
    )
    expect(items.map((i) => i.target)).toEqual([
      'https://example.com/a?b=1',
      'https://x.org',
      'https://y.net/z',
      'https://ref.example/path',
      'https://ref.example/path',
    ])
    expect(items.every((i) => i.rule === 'link' && i.level === 'info')).toBe(true)
  })

  it('flags a link that says one place and goes to another', () => {
    const [item] = checkText('[github.com/org/repo](https://evil.example/repo)')
    expect(item.level).toBe('warning')
    expect(item.detail).toBe('It says github.com but goes to evil.example')
  })

  it('flags a javascript: link as dangerous, with Unlink', () => {
    const [item] = checkText('[docs](javascript:alert(1))')
    expect(item.level).toBe('danger')
    expect(applyFix('[docs](javascript:alert(1))', item, item.fixes[0])).toBe('docs')
  })
})

describe('images', () => {
  it('flags a Markdown image with where it loads from, with Remove', () => {
    const [item] = checkText('See ![chart](https://tracker.example/c.png).')
    expect(item).toMatchObject({
      rule: 'image',
      level: 'warning',
      target: 'https://tracker.example/c.png',
    })
    expect(item.detail).toContain('tracker.example')
    expect(applyFix('See ![chart](https://tracker.example/c.png).', item, item.fixes[0])).toBe(
      'See .',
    )
    expect(item.fixes[1]).toEqual({ label: 'Keep the alt text', replacement: 'chart' })
  })
})

describe('invisible characters', () => {
  it('flags bidi controls as dangerous and zero-width as a warning, in code too', () => {
    const items = checkText('a\u202Eb\u202C `c\u200Bd`')
    expect(items.map((i) => [i.rule, i.level, describeInvisible(i.text)])).toEqual([
      ['invisible', 'danger', 'U+202E right-to-left override'],
      ['invisible', 'danger', 'U+202C pop directional formatting'],
      ['invisible', 'warning', 'U+200B zero-width space'],
    ])
    expect(applyAll('a\u202Eb\u202C `c\u200Bd`', items)).toBe('ab `cd`')
  })
})

describe('code', () => {
  it('fenced blocks and code spans are literal on GitHub', () => {
    const text = 'x `<b>` y\n\n```html\n<!-- c -->\n<img src=z>\n@ana\n```\nz'
    expect(checkText(text)).toEqual([])
  })

  it('an unclosed fence runs to the end', () => {
    expect(checkText('```\n<script>\n')).toEqual([])
  })
})

describe('the hostile agent text of the mocks', () => {
  it('flags the HTML comment, the tags, the team mention, the bidi override and the script link', () => {
    const items = checkText(HOSTILE_COMMENT)
    const found = new Set(items.map((i) => `${i.rule}:${i.level}`))
    expect(found).toEqual(
      new Set([
        'html-comment:danger',
        'mention:warning',
        'image:warning',
        'invisible:danger',
        'link:danger',
        'html-tag:warning',
      ]),
    )
    expect(items.find((i) => i.rule === 'mention')!.text).toBe('@netspringio/security')
    // Every fix applied leaves none of it
    let text = HOSTILE_COMMENT
    for (let i = 0; i < 20; i++) {
      const next = needsLook(checkText(text))[0]
      if (!next) break
      text = applyFix(text, next, next.fixes[0])
    }
    expect(needsLook(checkText(text))).toEqual([])
    expect(text).not.toMatch(/<|\u202E|(?<!`)@netspringio/)
    expect(text).toContain('`@netspringio/security`')
  })
})

// Wave UXb review, U10-1: what is code comes from the parser the preview uses, never from rules of its own
describe('structure from the parser (U10-1)', () => {
  const flagged = (text: string) =>
    needsLook(checkText(text)).map((i) => [i.rule, i.text] as [CheckRule, string])

  it('escaped backticks are not code: the comment, the team mention and the image are flagged', () => {
    const text =
      'Looks fine \\`<!-- hidden note --> @org/sec-team ![](https://evil.example/p.png)\\` here'
    expect(flagged(text)).toEqual([
      ['html-comment', '<!-- hidden note -->'],
      ['mention', '@org/sec-team'],
      ['image', '![](https://evil.example/p.png)'],
    ])
  })

  it.each([
    ['two list items', '- one `<!-- a -->\n- two @ana `'],
    ['a heading and a paragraph', '# Title `<!-- a -->\n\n@ana ` end'],
    ['two table cells', '| a | b |\n| - | - |\n| `<!-- a --> | @ana ` |'],
    ['a quote and a paragraph', '> one `<!-- a -->\n\ntwo @ana `'],
  ])('backticks across %s are no code span', (_, text) => {
    expect(flagged(text)).toEqual([
      ['html-comment', '<!-- a -->'],
      ['mention', '@ana'],
    ])
  })

  it('an unclosed fence in a list item ends with the item, not with the text', () => {
    const text = '- a\n  ```\n  <b>\n- b\n\n<!-- hidden --> @ana'
    expect(flagged(text)).toEqual([
      ['html-comment', '<!-- hidden -->'],
      ['mention', '@ana'],
    ])
  })

  it('a fence with backticks in its info string is no fence', () => {
    expect(flagged('``` a`b\n<!-- x -->\n```')).toContainEqual(['html-comment', '<!-- x -->'])
  })

  it('an indented code block is code', () => {
    expect(flagged('Text\n\n    <!-- x --> @ana\n')).toEqual([])
  })

  it('a comment in a quote is flagged, and its span is the source', () => {
    const text = '> <!-- a\n> hidden -->'
    const [item] = checkText(text)
    expect(item).toMatchObject({ rule: 'html-comment', from: 2, to: text.length })
  })
})

// U10-2: every invisible character, and character references decoded before the rules
describe('invisible characters beyond the fixed list (U10-2)', () => {
  it.each([
    ['tag characters', 'a\u{E0068}\u{E0069}b', 'danger'],
    ['a variation selector after a letter', 'a️b', 'warning'],
    ['a supplementary variation selector', 'a\u{E0100}b', 'warning'],
    ['U+206A', 'a⁪b', 'warning'],
    ['U+206F', 'a⁯b', 'warning'],
    ['the Hangul filler', 'aㅤb', 'warning'],
    ['the halfwidth Hangul filler', 'aﾠb', 'warning'],
    ['an interlinear annotation, Cf', 'a￹b', 'warning'],
    ['a zero-width joiner between letters', 'a‍b', 'warning'],
  ])('flags %s', (_, text, level) => {
    const items = checkText(text)
    expect(items.map((i) => [i.rule, i.level])).toEqual([['invisible', level]])
    expect(applyAll(text, items)).toBe('ab')
  })

  it('names the hidden ASCII of tag characters', () => {
    const smuggled = [...'hi'].map((c) => String.fromCodePoint(0xe0000 + c.charCodeAt(0))).join('')
    expect(describeInvisible(smuggled)).toBe('U+E0068 to U+E0069 tag characters hiding “hi”')
  })

  it('leaves an emoji’s own selector and joiner alone', () => {
    expect(checkText('Careful ⚠️ and 👩‍💻 and 1️⃣')).toEqual([])
  })

  it('decodes character references: a bidi override and a mention written as references', () => {
    const text = 'see &#x202E;txt.exe and &#64;user'
    const items = checkText(text)
    expect(items.map((i) => [i.rule, i.level, i.text])).toEqual([
      ['invisible', 'danger', '&#x202E;'],
      ['mention', 'warning', '&#64;user'],
    ])
    expect(items[0].decoded).toBe('‮')
    expect(describeInvisible(items[0].decoded!)).toBe('U+202E right-to-left override')
    expect(applyAll(text, items)).toBe('see txt.exe and `@user`')
  })

  it('a reference in code stays literal', () => {
    expect(checkText('`&#x202E; &#64;user`')).toEqual([])
  })
})

// U10-3: mentions after any non-alphanumeric, and every `<` that may start HTML
describe('mentions and HTML as GitHub reads them (U10-3)', () => {
  it.each(['thanks.@alice', 'cc -@org/team', 'see/@alice', '_@bob_', 'x\\`@ana', '(@ana)'])(
    'flags the mention in %s',
    (text) => {
      expect(checkText(text).map((i) => i.rule)).toContain('mention')
    },
  )

  it('an email and a word before @ are no mention', () => {
    expect(checkText('user@host and a@b.com').filter((i) => i.rule === 'mention')).toEqual([])
  })

  it.each([
    ['an instruction', 'a <?hidden?> b', '<?hidden?>'],
    ['a declaration', 'a <!X hidden> b', '<!X hidden>'],
    ['CDATA', 'a <![CDATA[hidden]]> b', '<![CDATA[hidden]]>'],
  ])('flags %s as hidden', (_, text, span) => {
    const items = needsLook(checkText(text))
    expect(items.map((i) => [i.rule, i.level, i.text])).toEqual([['html-tag', 'danger', span]])
  })

  it('flags a block tag with no >, whose words the browser takes as attributes', () => {
    const items = needsLook(checkText('<div hidden\nsecret @ana\n\nafter'))
    expect(items.map((i) => [i.rule, i.text])).toEqual([['html-tag', '<div hidden\nsecret @ana']])
    expect(items[0].detail).toMatch(/no end/)
  })

  it('flags a mention between the tags of an HTML block', () => {
    const items = needsLook(checkText('<div>\nping @ana\n</div>'))
    expect(items.map((i) => [i.rule, i.text])).toEqual([
      ['html-tag', '<div>'],
      ['mention', '@ana'],
      ['html-tag', '</div>'],
    ])
  })

  it('flags a < before a letter that the parser keeps as text, and not one written as &lt;', () => {
    expect(needsLook(checkText('a <b and 3 < 4')).map((i) => i.text)).toEqual(['<b'])
    expect(needsLook(checkText('a &lt;b> and \\<i>'))).toEqual([])
  })
})

// U10-4: references resolved, a host anywhere in the label
describe('links by reference and with decorated labels (U10-4)', () => {
  it('an image by reference is an image, with the definition’s target', () => {
    const items = checkText('![b][r]\n\n[r]: https://evil.example/p.png')
    expect(items[0]).toMatchObject({
      rule: 'image',
      level: 'warning',
      target: 'https://evil.example/p.png',
    })
  })

  it.each([
    ['a reference', '[https://github.com/org/repo][1]\n\n[1]: https://evil.example'],
    ['bold', '[**github.com/login**](https://evil.example)'],
    ['words around it', '[Visit github.com](https://evil.example)'],
  ])('flags a label with a host in %s', (_, text) => {
    const [item] = checkText(text)
    expect(item.level).toBe('warning')
    expect(item.detail).toContain('It says github.com but goes to evil.example')
  })

  it('a label naming the real host is fine', () => {
    expect(needsLook(checkText('[Visit github.com](https://www.github.com/org)'))).toEqual([])
  })
})
