// The pre-post check (UX §5): each rule, code left alone, the fixes, and the hostile agent text of the mocks
import { describe, expect, it } from 'vitest'
import { HOSTILE_COMMENT } from '../../mocks/drafts'
import {
  applyAll,
  applyFix,
  checkText,
  codeRanges,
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
    expect(needsLook(checkText('mail a@b.com, `@ana`, ```\n@bob\n```'))).toEqual([])
    expect(checkText('https://x.com/@ana').map((i) => i.rule)).toEqual(['link'])
  })
})

describe('links', () => {
  it('lists every link with its full target', () => {
    const items = checkText(
      '[docs](https://example.com/a?b=1) and <https://x.org> and https://y.net/z. Ref [r].\n\n[r]: https://ref.example/path',
    )
    expect(items.map((i) => i.target)).toEqual([
      'https://example.com/a?b=1',
      'https://x.org',
      'https://y.net/z',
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
    expect(codeRanges(text).length).toBe(2)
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
