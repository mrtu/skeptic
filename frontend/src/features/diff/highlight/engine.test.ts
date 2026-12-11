import { describe, expect, it } from 'vitest'
import { tokenize } from './engine'
import { languageOf, loadParser, type LanguageId } from './languages'
import type { LineTokens } from './types'

/** Every line of `text` tokenized at once, as `[text, class]` pairs per line. */
async function runs(language: LanguageId, text: string): Promise<[string, string][][]> {
  const parser = await loadParser(language)
  const count = text.split('\n').length
  const job = tokenize(parser, text, [[1, count]])
  while (!job.step(Infinity, () => 0));
  return [...job.lines.entries()]
    .sort(([a], [b]) => a - b)
    .map(([, line]) => line.tokens.map(([from, to, cls]) => [line.text.slice(from, to), cls]))
}

/** The class of the first run whose text is `word`, in any line. */
async function classesOf(language: LanguageId, text: string) {
  const all = (await runs(language, text)).flat()
  return (word: string) => all.find(([t]) => t === word)?.[1]
}

describe('languageOf', () => {
  it.each([
    ['a/B.java', 'java'],
    ['x.ts', 'typescript'],
    ['x.mts', 'typescript'],
    ['x.tsx', 'tsx'],
    ['x.js', 'javascript'],
    ['x.jsx', 'jsx'],
    ['q.SQL', 'sql'],
    ['c.yml', 'yaml'],
    ['c.yaml', 'yaml'],
    ['p.json', 'json'],
    ['README.md', 'markdown'],
    ['s.css', 'css'],
    ['i.html', 'html'],
  ])('%s is %s', (path, language) => {
    expect(languageOf(path)).toBe(language)
  })

  it.each([
    'Build.kt',
    'schema.graphql',
    'Makefile',
    '.gitignore',
    'a.png',
    'dir.java/file',
    'x.constructor',
    'x.__proto__',
  ])('%s stays plain', (path) => {
    expect(languageOf(path)).toBeUndefined()
  })
})

describe('tokenize', () => {
  it('colours Java as GitHub does', async () => {
    const of = await classesOf(
      'java',
      [
        '@Override',
        'public final class Foo extends Bar {',
        '  private static int x = 42; // note',
        '  String s = "hi";',
        '  void run(List<String> a) { this.go(a, null, true); }',
        '}',
      ].join('\n'),
    )
    expect(of('public')).toBe('tok-keyword')
    expect(of('class')).toBe('tok-keyword')
    expect(of('int')).toBe('tok-keyword')
    expect(of('Override')).toBe('tok-constant')
    expect(of('Foo')).toBe('tok-type')
    expect(of('Bar')).toBe('tok-type')
    expect(of('String')).toBe('tok-type')
    expect(of('42')).toBe('tok-constant')
    expect(of('null')).toBe('tok-constant')
    expect(of('true')).toBe('tok-constant')
    expect(of('"hi"')).toBe('tok-string')
    expect(of('// note')).toBe('tok-comment')
    expect(of('run')).toBe('tok-function')
    expect(of('go')).toBe('tok-function')
    // A plain name stays plain
    expect(of('x')).toBeUndefined()
  })

  it('colours TypeScript, with types', async () => {
    const of = await classesOf(
      'typescript',
      'import { a } from "b"\nconst x: number = 1 // c\nfunction f<T>(p: T) { return /ab+/g.test(`t${p}`) }',
    )
    expect(of('import')).toBe('tok-keyword')
    expect(of('const')).toBe('tok-keyword')
    expect(of('"b"')).toBe('tok-string')
    expect(of('number')).toBe('tok-type')
    expect(of('1')).toBe('tok-constant')
    expect(of('// c')).toBe('tok-comment')
    expect(of('f')).toBe('tok-function')
    expect(of('/ab+/g')).toBe('tok-regexp')
    expect(of('test')).toBe('tok-function')
  })

  it.each(['tsx', 'jsx'] as const)('colours JSX in %s', async (language) => {
    const of = await classesOf(language, 'const e = <div className="x">{p}</div>')
    expect(of('div')).toBe('tok-tag')
    expect(of('"x"')).toBe('tok-string')
    expect(of('const')).toBe('tok-keyword')
  })

  it('colours JavaScript', async () => {
    const of = await classesOf('javascript', 'let n = 3 /* c */\nexport default n')
    expect(of('let')).toBe('tok-keyword')
    expect(of('3')).toBe('tok-constant')
    expect(of('/* c */')).toBe('tok-comment')
  })

  it('colours SQL', async () => {
    const of = await classesOf('sql', "SELECT id FROM t WHERE name = 'x' -- c")
    expect(of('SELECT')).toBe('tok-keyword')
    expect(of("'x'")).toBe('tok-string')
    expect(of('-- c')).toBe('tok-comment')
  })

  it('colours YAML: keys, values and comments', async () => {
    const of = await classesOf('yaml', 'server:\n  port: "80" # c\n  name: app')
    expect(of('server')).toBe('tok-tag')
    expect(of('port')).toBe('tok-tag')
    expect(of('"80"')).toBe('tok-string')
    expect(of('app')).toBe('tok-string')
    expect(of('# c')).toBe('tok-comment')
  })

  it('colours JSON: keys apart from strings', async () => {
    const of = await classesOf('json', '{"a": 1, "b": [true, null, "s"]}')
    expect(of('"a"')).toBe('tok-constant')
    expect(of('1')).toBe('tok-constant')
    expect(of('true')).toBe('tok-constant')
    expect(of('"s"')).toBe('tok-string')
  })

  it('colours Markdown headings and emphasis', async () => {
    const all = (await runs('markdown', '# Title\n\nSome *em* and **strong**')).flat()
    expect(all).toEqual([
      ['# Title', 'tok-heading'],
      ['*em*', 'tok-emphasis'],
      ['**strong**', 'tok-strong'],
    ])
  })

  it('colours CSS', async () => {
    const of = await classesOf('css', '.a { color: red; width: 2px } /* c */')
    expect(of('/* c */')).toBe('tok-comment')
    expect(of('2px')).toBe('tok-constant')
    expect(of('a')).toBe('tok-type')
  })

  it('colours HTML', async () => {
    const of = await classesOf('html', '<a href="x">t</a><!-- c -->')
    expect(of('a')).toBe('tok-tag')
    expect(of('href')).toBe('tok-constant')
    expect(of('"x"')).toBe('tok-string')
    expect(of('<!-- c -->')).toBe('tok-comment')
  })

  it('splits a run over lines, and parses a line in the context of the whole file', async () => {
    const parser = await loadParser('java')
    const text = 'class A {\n  /* one\n  int x = 1;\n  */\n  int y = 2;\n}'
    // Only line 3 is wanted: alone it would be code, in the file it is inside the comment
    const job = tokenize(parser, text, [[3, 3]])
    while (!job.step(Infinity, () => 0));
    expect([...job.lines.keys()]).toEqual([3])
    const line = job.lines.get(3) as LineTokens
    expect(line.text).toBe('  int x = 1;')
    expect(line.tokens).toEqual([[0, 12, 'tok-comment']])
  })

  it('numbers the lines of a part of a file from its first line', async () => {
    const parser = await loadParser('java')
    const job = tokenize(parser, 'int a;\nint b;', [[41, 42]], 41)
    while (!job.step(Infinity, () => 0));
    expect([...job.lines.keys()]).toEqual([41, 42])
    expect(job.lines.get(42)?.text).toBe('int b;')
  })

  it('drops a carriage return at the end of a line', async () => {
    const parser = await loadParser('java')
    const job = tokenize(parser, 'int a;\r\nint b;\r\n', [[1, 2]])
    while (!job.step(Infinity, () => 0));
    expect(job.lines.get(1)?.text).toBe('int a;')
  })

  it('works in slices: a step past its time returns before the parse is done', async () => {
    const parser = await loadParser('java')
    const body = Array.from({ length: 4000 }, (_, n) => `  int v${n} = ${n}; // ${n}`)
    const text = ['class Big {', ...body, '}'].join('\n')
    const job = tokenize(parser, text, [
      [2, 3],
      [3000, 3001],
    ])
    let clock = 0
    // The clock moves one unit for each look at it: a slice of 5 stops after a few parse steps
    const now = () => clock++
    let slices = 1
    while (!job.step(clock + 5, now)) slices++
    expect(slices).toBeGreaterThan(10)
    expect(job.lines.get(3000)?.tokens).toContainEqual([2, 5, 'tok-keyword'])
  })
})
