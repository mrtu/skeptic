import { describe, it, expect } from 'vitest'
import { render, screen } from '@testing-library/react'
import { htmlText } from './dropHtml'
import { SafeMarkdown } from './SafeMarkdown'

describe('SafeMarkdown', () => {
  it('renders plain markdown text', () => {
    const markdown = '# Hello\n\nThis is a **test**.'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Hello')
    expect(screen.getByText(/This is a/)).toBeInTheDocument()
  })

  it('blocks raw HTML script tags', () => {
    const markdown = 'Hello <script>alert("xss")</script> world'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    // Script tag should not be rendered
    expect(document.querySelector('script')).toBeNull()
    // Text content should be safe
    expect(screen.getByText(/Hello/)).toBeInTheDocument()
  })

  it('blocks javascript: URLs in links', () => {
    const markdown = '[Click me](javascript:alert("xss"))'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    // Should not render as a link
    expect(screen.queryByRole('link')).toBeNull()
    // Should show blocked message
    expect(screen.getByText(/blocked link/)).toBeInTheDocument()
  })

  it('blocks data: URLs in links', () => {
    const markdown = '[Click me](data:text/html,<script>alert("xss")</script>)'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    expect(screen.queryByRole('link')).toBeNull()
    expect(screen.getByText(/blocked link/)).toBeInTheDocument()
  })

  it('shows full URL next to link text', () => {
    const markdown = '[GitHub](https://github.com)'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    const link = screen.getByRole('link')
    // The href is the parsed URL, which adds the root path
    expect(link).toHaveAttribute('href', 'https://github.com/')
    expect(link).toHaveTextContent('GitHub [https://github.com/]')
  })

  it('adds rel="noopener noreferrer" to links', () => {
    const markdown = '[Link](https://example.com)'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    const link = screen.getByRole('link')
    expect(link).toHaveAttribute('rel', 'noopener noreferrer')
    expect(link).toHaveAttribute('target', '_blank')
  })

  it('allows data: URIs in images', () => {
    const markdown = '![alt text](data:image/png;base64,iVBORw0KGgo=)'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    const img = screen.getByRole('img')
    expect(img).toHaveAttribute('src', 'data:image/png;base64,iVBORw0KGgo=')
    expect(img).toHaveAttribute('alt', 'alt text')
  })

  it('blocks remote images and shows link instead', () => {
    const markdown = '![remote](https://evil.com/image.png)'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    // Should not render as img
    expect(screen.queryByRole('img')).toBeNull()
    // Should show blocked message with link
    expect(screen.getByText(/remote image blocked/)).toBeInTheDocument()
    const link = screen.getByRole('link')
    expect(link).toHaveAttribute('href', 'https://evil.com/image.png')
  })

  it('handles reference-style links', () => {
    const markdown = '[link][ref]\n\n[ref]: https://example.com'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    const link = screen.getByRole('link')
    expect(link).toHaveAttribute('href', 'https://example.com/')
    expect(link).toHaveTextContent('link [https://example.com/]')
  })

  it('handles autolinks', () => {
    const markdown = '<https://example.com>'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    const link = screen.getByRole('link')
    expect(link).toHaveAttribute('href', 'https://example.com/')
  })

  it('handles HTML entities', () => {
    const markdown = 'Hello &lt;script&gt; world'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    expect(screen.getByText(/Hello <script> world/)).toBeInTheDocument()
  })

  it('handles very long lines without breaking', () => {
    const longLine = 'a'.repeat(10000)
    const markdown = `# Title\n\n${longLine}`

    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    expect(screen.getByRole('heading', { level: 1 })).toHaveTextContent('Title')
    expect(screen.getByText(longLine)).toBeInTheDocument()
  })

  it('handles GitHub-flavored markdown tables', () => {
    const markdown = `| Header 1 | Header 2 |
|----------|----------|
| Cell 1   | Cell 2   |`

    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    expect(screen.getByRole('table')).toBeInTheDocument()
    expect(screen.getByText('Header 1')).toBeInTheDocument()
    expect(screen.getByText('Cell 1')).toBeInTheDocument()
  })

  it('handles strikethrough text', () => {
    const markdown = '~~deleted text~~'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    const deleted = screen.getByText('deleted text')
    expect(deleted.tagName).toBe('DEL')
  })

  it('handles task lists', () => {
    const markdown = '- [x] Done\n- [ ] Todo'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    expect(screen.getByText(/Done/)).toBeInTheDocument()
    expect(screen.getByText(/Todo/)).toBeInTheDocument()
  })

  it('blocks inline HTML tags', () => {
    const markdown = 'Hello <div onclick="alert(1)">world</div>'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    // No div should be rendered
    expect(screen.getByText(/Hello/)).toBeInTheDocument()
    expect(document.querySelector('div[onclick]')).toBeNull()
  })

  it('drops raw HTML, comments and pictures alike, with html="drop", keeping the text between tags', () => {
    const markdown =
      '<!-- bot -->\n<picture><img src="https://bot.example/a.svg" alt="Bot"></picture>\n\nSee <b>this</b> <script>x()</script> **now**'
    const { container } = render(<SafeMarkdown html="drop">{markdown}</SafeMarkdown>)
    expect(container.textContent).not.toMatch(/<|bot -->/)
    expect(container.textContent).toMatch(/See this x\(\) now/)
    expect(container.querySelector('picture, img, b, script')).toBeNull()
    expect(screen.getByText('now').tagName).toBe('STRONG')
  })

  it.each([
    [
      'details',
      '<details>\n<summary>Why</summary>\nThe cache key ignores the org.\n</details>',
      'Why The cache key ignores the org.',
    ],
    ['a table', '<table>\n<tr><td>org</td><td>missing</td></tr>\n</table>', 'orgmissing'],
    ['a div', '<div align="center">\nCentred words\n</div>', 'Centred words'],
    ['a heading', '<h3>Summary</h3>', 'Summary'],
  ])(
    'keeps the text of an HTML block with html="drop", tags removed (F23-1): %s',
    (_, markdown, text) => {
      const { container } = render(<SafeMarkdown html="drop">{markdown}</SafeMarkdown>)
      expect(container.textContent).toContain(text)
      expect(container.textContent).not.toMatch(/[<>]/)
      expect(container.querySelector('details, summary, table, td, h3, div[align]')).toBeNull()
    },
  )

  it('marks a comment with no end, which hides the rest of the text, with html="drop" (F23-1)', () => {
    // CommonMark runs it to the end, as GitHub hides it: the mark says something is not shown
    const markdown = 'Before.\n\n<!-- generated\nhidden words\n\nAfter.'
    const { container } = render(<SafeMarkdown html="drop">{markdown}</SafeMarkdown>)
    expect(container.textContent).toContain('Before.')
    expect(container.textContent).toContain('[HTML comment not shown]')
    expect(container.textContent).not.toContain('hidden words')
    // A closed comment goes without a mark, as on GitHub
    const closed = render(<SafeMarkdown html="drop">{'<!-- bot -->\n\nText'}</SafeMarkdown>)
    expect(closed.container.textContent).toBe('Text')
  })

  it('drops markup in linear time: no regex backtracks over a long run of < (U9-6)', () => {
    const text = '<div ' + '<a'.repeat(150_000) + ' <!--' + '<!--'.repeat(50_000)
    const started = performance.now()
    const { text: shown } = htmlText(text)
    expect(performance.now() - started).toBeLessThan(1000)
    // With no > anywhere, nothing is a tag: the words stay, the unclosed comment hides the rest
    expect(shown.startsWith('<div <a<a')).toBe(true)
    expect(htmlText('a <b>c</b> <!-- x --> d <!-- e').text).toBe('a c  d ')
    expect(htmlText('a <!-- e').hidden).toBe(true)
  })

  it('keeps hostile HTML inert with html="drop"', () => {
    const markdown =
      '<div>\n<img src=x onerror="window.__drop=1"><iframe src="https://evil.example"></iframe>\n<a href="javascript:alert(1)">click</a>\n</div>'
    const { container } = render(<SafeMarkdown html="drop">{markdown}</SafeMarkdown>)
    expect(container.querySelector('img, iframe, a, .safe-markdown div')).toBeNull()
    expect(container.textContent).toBe('click')
  })

  it('shows raw HTML as text by default, so generics outside code stay', () => {
    render(<SafeMarkdown>{'Returns a List<String> here'}</SafeMarkdown>)
    expect(screen.getByText('Returns a List<String> here')).toBeInTheDocument()
  })

  it('handles images with no source', () => {
    const markdown = '![alt text]()'
    render(<SafeMarkdown>{markdown}</SafeMarkdown>)

    expect(screen.queryByRole('img')).toBeNull()
  })

  describe('hostile URLs', () => {
    const hostileLinks = [
      '[x](JaVaScRiPt:alert(1))',
      '[x](JAVASCRIPT:alert(1))',
      '[x]( javascript:alert(1))',
      '[x](<\tjavascript:alert(1)>)',
      '[x](java&#x09;script:alert(1))',
      '[x](&#106;avascript:alert(1))',
      '[x](vbscript:msgbox(1))',
      '[x](data:text/html,<script>alert(1)</script>)',
      '[x][r]\n\n[r]: JavaScript:alert(1)',
      '![x](javascript:alert(1))',
      '![x](JaVaScRiPt:alert(1))',
    ]

    it.each(hostileLinks)('never renders a non-http href or src for %s', (markdown) => {
      const { container } = render(<SafeMarkdown>{markdown.replace(/\\n/g, '\n')}</SafeMarkdown>)
      container.querySelectorAll('[href]').forEach((el) => {
        expect(el.getAttribute('href')).toMatch(/^(https?:|mailto:)/)
      })
      container.querySelectorAll('[src]').forEach((el) => {
        expect(el.getAttribute('src')).toMatch(
          /^(data:image\/(png|jpeg|gif|webp);base64,|http:\/\/localhost)/,
        )
      })
    })

    it('blocks SVG data images, which are not raster', () => {
      const { container } = render(
        <SafeMarkdown>{'![x](data:image/svg+xml,<svg onload="alert(1)"></svg>)'}</SafeMarkdown>,
      )
      expect(container.querySelector('img')).toBeNull()
    })

    it('blocks protocol-relative remote images', () => {
      const { container } = render(<SafeMarkdown>{'![x](//evil.example/a.png)'}</SafeMarkdown>)
      expect(container.querySelector('img')).toBeNull()
      expect(container.querySelector('a')?.getAttribute('href')).toBe('http://evil.example/a.png')
    })

    it('shows the parsed URL, so the shown text matches the real target', () => {
      const { container } = render(<SafeMarkdown>{'[docs](HTTPS://Example.COM/a)'}</SafeMarkdown>)
      const a = container.querySelector('a')
      expect(a?.getAttribute('href')).toBe('https://example.com/a')
      expect(a?.textContent).toContain('[https://example.com/a]')
    })
  })

  // Wave UXb review, U10-2: invisible characters are shown after parsing, so references are caught too
  describe('invisible characters', () => {
    it('shows a bidi override written as a reference, never applying it', () => {
      const { container } = render(<SafeMarkdown>{'see &#x202E;txt.exe'}</SafeMarkdown>)
      expect(container.textContent).toBe('see ⟨U+202E⟩txt.exe')
    })

    it.each([
      ['tag characters', 'a\u{E0068}b', 'a⟨U+E0068⟩b'],
      ['a variation selector', 'a\uFE0Fb', 'a⟨U+FE0F⟩b'],
      ['U+206A', 'a\u206Ab', 'a⟨U+206A⟩b'],
      ['the Hangul filler', 'a\u3164b', 'a⟨U+3164⟩b'],
      ['a zero-width space in code', '`a\u200Bb`', 'a⟨U+200B⟩b'],
      ['a bidi override in a fence', '```\na\u202Eb\n```', 'a⟨U+202E⟩b\n'],
    ])('shows %s', (_, markdown, text) => {
      const { container } = render(<SafeMarkdown>{markdown}</SafeMarkdown>)
      expect(container.textContent).toBe(text)
    })

    it('leaves emoji alone', () => {
      const { container } = render(<SafeMarkdown>{'⚠️ 👩‍💻'}</SafeMarkdown>)
      expect(container.textContent).toBe('⚠️ 👩‍💻')
    })

    it('shows them in a blocked image’s alt text', () => {
      const { container } = render(
        <SafeMarkdown>{'![a\u202Eb](https://evil.example/p.png)'}</SafeMarkdown>,
      )
      expect(container.textContent).toContain('a⟨U+202E⟩b')
    })
  })
})
