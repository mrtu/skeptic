import { act, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  describeKeys,
  normaliseKeys,
  SEQUENCE_TIMEOUT_MS,
  ShortcutConflictError,
  ShortcutRegistry,
  ShortcutRegistryContext,
  useShortcut,
} from './shortcuts'

let registry: ShortcutRegistry
let detach: () => void

beforeEach(() => {
  registry = new ShortcutRegistry()
  detach = registry.attach(document)
  document.body.innerHTML = ''
})

afterEach(() => {
  detach()
  vi.useRealTimers()
})

function press(key: string, init: KeyboardEventInit = {}, target: Element = document.body) {
  const event = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true, ...init })
  target.dispatchEvent(event)
  return event
}

describe('keys', () => {
  it('normalises modifiers, case and spacing', () => {
    expect(normaliseKeys('Shift+D')).toBe('shift+d')
    expect(normaliseKeys('meta+shift+P')).toBe('shift+meta+p')
    expect(normaliseKeys('  g   q ')).toBe('g q')
    expect(() => normaliseKeys('hyper+x')).toThrow()
    expect(() => normaliseKeys('')).toThrow()
  })

  it('reads keys aloud', () => {
    expect(describeKeys('g q')).toBe('g then q')
    expect(describeKeys('shift+d')).toBe('Shift D')
    expect(describeKeys('?')).toBe('?')
  })
})

describe('the registry', () => {
  it('rejects a duplicate key in the same scope', () => {
    registry.register('r', vi.fn(), { scope: 'queue', description: 'Review' })
    expect(() =>
      registry.register('R', vi.fn(), { scope: 'queue', description: 'Re-review' }),
    ).toThrow(ShortcutConflictError)
  })

  it('rejects a key two live scopes would share, and never takes one over a global one (UX6-4)', () => {
    const off = registry.register('j', vi.fn(), { scope: 'queue', description: 'Next row' })
    // Both mounted at once: one of them would never run
    expect(() =>
      registry.register('j', vi.fn(), { scope: 'pr', description: 'Next file' }),
    ).toThrow(ShortcutConflictError)
    // One screen after the other is fine
    off()
    const next = vi.fn()
    registry.register('j', next, { scope: 'pr', description: 'Next file' })
    press('j')
    expect(next).toHaveBeenCalledOnce()
    registry.register('?', vi.fn(), { description: 'Help' })
    expect(() => registry.register('?', vi.fn(), { scope: 'pr', description: 'x' })).toThrow(
      ShortcutConflictError,
    )
  })

  it('rejects a key that is the start of a sequence, and the other way round', () => {
    registry.register('g q', vi.fn(), { description: 'Queue' })
    expect(() => registry.register('g', vi.fn(), { scope: 'pr', description: 'x' })).toThrow(
      ShortcutConflictError,
    )
    registry.register('t', vi.fn(), { scope: 'pr', description: 'Tree' })
    expect(() => registry.register('t x', vi.fn(), { scope: 'pr', description: 'x' })).toThrow(
      ShortcutConflictError,
    )
  })

  it('frees the key on removal', () => {
    const off = registry.register('v', vi.fn(), { scope: 'pr', description: 'Viewed' })
    off()
    expect(() =>
      registry.register('v', vi.fn(), { scope: 'pr', description: 'Viewed' }),
    ).not.toThrow()
  })

  it('runs a single key, a chord and a symbol', () => {
    const help = vi.fn()
    const theme = vi.fn()
    const slash = vi.fn()
    registry.register('?', help, { description: 'Help' })
    registry.register('shift+d', theme, { description: 'Theme' })
    registry.register('/', slash, { description: 'Focus the PR input' })
    expect(press('?', { shiftKey: true }).defaultPrevented).toBe(true)
    press('D', { shiftKey: true })
    press('d')
    press('/')
    expect(help).toHaveBeenCalledOnce()
    expect(theme).toHaveBeenCalledOnce()
    expect(slash).toHaveBeenCalledOnce()
  })

  it('runs sequences such as g q, within the timeout', () => {
    vi.useFakeTimers()
    const queue = vi.fn()
    const jobs = vi.fn()
    registry.register('g q', queue, { description: 'Queue' })
    registry.register('g j', jobs, { description: 'Jobs' })
    press('g')
    press('q')
    expect(queue).toHaveBeenCalledOnce()
    press('g')
    vi.advanceTimersByTime(SEQUENCE_TIMEOUT_MS + 1)
    press('j')
    expect(jobs).not.toHaveBeenCalled()
    press('g')
    press('x')
    press('g')
    press('j')
    expect(jobs).toHaveBeenCalledOnce()
  })

  it.each([
    ['an input', '<input type="text" />', 'input'],
    ['a textarea', '<textarea></textarea>', 'textarea'],
    ['contenteditable', '<div contenteditable="true"><span>x</span></div>', 'span'],
    ['the Monaco editor', '<div class="monaco-editor"><textarea></textarea></div>', 'textarea'],
    [
      'a CodeMirror editor',
      '<div class="cm-editor"><div class="cm-content">x</div></div>',
      '.cm-content',
    ],
  ])('ignores keys typed in %s, except Escape', (_, html, selector) => {
    const typed = vi.fn()
    const escape = vi.fn()
    registry.register('j', typed, { description: 'Next' })
    registry.register('g q', typed, { description: 'Queue' })
    registry.register('escape', escape, { description: 'Close' })
    document.body.innerHTML = html
    const target = document.body.querySelector(selector)!
    press('j', {}, target)
    press('g', {}, target)
    press('q', {}, target)
    expect(press('j', {}, target).defaultPrevented).toBe(false)
    expect(typed).not.toHaveBeenCalled()
    press('Escape', {}, target)
    expect(escape).toHaveBeenCalledOnce()
  })

  it('ignores keys while a modal dialog is open, Escape included, so it closes the dialog (UX6-5)', () => {
    const typed = vi.fn()
    const escape = vi.fn()
    registry.register('j', typed, { description: 'Next' })
    registry.register('escape', escape, { description: 'Close the pane' })
    document.body.innerHTML = '<dialog open><p>x</p></dialog>'
    press('j')
    expect(press('Escape').defaultPrevented).toBe(false)
    expect(typed).not.toHaveBeenCalled()
    expect(escape).not.toHaveBeenCalled()
  })

  it.each([
    ['a checkbox', '<input type="checkbox" />'],
    ['a radio', '<input type="radio" />'],
    ['a button', '<button type="button">x</button>'],
  ])('takes letters on %s, which types no text (UX6-5)', (_, html) => {
    const typed = vi.fn()
    registry.register('v', typed, { description: 'Viewed' })
    document.body.innerHTML = html
    press('v', {}, document.body.firstElementChild!)
    expect(typed).toHaveBeenCalledOnce()
  })

  it.each([
    ['a button', '<button type="button">x</button>'],
    ['a link', '<a href="/x">x</a>'],
    ['a menu item', '<div role="menuitem" tabindex="0">x</div>'],
  ])('leaves Enter to %s, which it presses (UX6-5)', (_, html) => {
    const open = vi.fn()
    registry.register('enter', open, { scope: 'queue', description: 'Open' })
    document.body.innerHTML = html
    expect(press('Enter', {}, document.body.firstElementChild!).defaultPrevented).toBe(false)
    expect(open).not.toHaveBeenCalled()
    press('Enter')
    expect(open).toHaveBeenCalledOnce()
  })

  it('takes a symbol typed with Option or AltGr as the symbol (UX6-6)', () => {
    const left = vi.fn()
    const right = vi.fn()
    registry.register('[', left, { scope: 'pr', description: 'Files pane' })
    registry.register(']', right, { scope: 'pr', description: 'Right pane' })
    // Option+8 on a Portuguese Mac, and AltGr+9 on Windows, which also reports Control
    press('[', { altKey: true })
    press(']', { altKey: true, ctrlKey: true })
    expect(left).toHaveBeenCalledOnce()
    expect(right).toHaveBeenCalledOnce()
    // A letter with Option is still another key
    const typed = vi.fn()
    registry.register('r', typed, { description: 'Review' })
    press('r', { altKey: true })
    expect(typed).not.toHaveBeenCalled()
  })

  it('does not run again while a key is held, unless asked to', () => {
    const theme = vi.fn()
    const next = vi.fn()
    registry.register('shift+d', theme, { description: 'Theme' })
    registry.register('n', next, { scope: 'pr', description: 'Next finding', repeat: true })
    press('D', { shiftKey: true })
    expect(press('D', { shiftKey: true, repeat: true }).defaultPrevented).toBe(true)
    press('n')
    press('n', { repeat: true })
    expect(theme).toHaveBeenCalledOnce()
    expect(next).toHaveBeenCalledTimes(2)
  })

  it('leaves keys with other modifiers alone', () => {
    const typed = vi.fn()
    registry.register('r', typed, { description: 'Review' })
    press('r', { metaKey: true })
    press('r', { ctrlKey: true })
    expect(typed).not.toHaveBeenCalled()
  })
})

describe('useShortcut', () => {
  function Screen({ onKey, keys = 'r' }: { onKey: () => void; keys?: string }) {
    useShortcut(keys, onKey, { scope: 'queue', description: 'Review the row' })
    return <p>queue</p>
  }

  it('registers while mounted, with the latest handler', () => {
    const first = vi.fn()
    const second = vi.fn()
    const { rerender, unmount } = render(
      <ShortcutRegistryContext.Provider value={registry}>
        <Screen onKey={first} />
      </ShortcutRegistryContext.Provider>,
    )
    expect(registry.list()).toEqual([{ keys: 'r', scope: 'queue', description: 'Review the row' }])
    rerender(
      <ShortcutRegistryContext.Provider value={registry}>
        <Screen onKey={second} />
      </ShortcutRegistryContext.Provider>,
    )
    act(() => {
      fireEvent.keyDown(document.body, { key: 'r' })
    })
    expect(first).not.toHaveBeenCalled()
    expect(second).toHaveBeenCalledOnce()
    unmount()
    expect(registry.list()).toEqual([])
  })

  it('a second screen taking the same key while the first is mounted fails loudly', () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    expect(() =>
      render(
        <ShortcutRegistryContext.Provider value={registry}>
          <Screen onKey={vi.fn()} />
          <Screen onKey={vi.fn()} />
        </ShortcutRegistryContext.Provider>,
      ),
    ).toThrow(ShortcutConflictError)
    expect(screen.queryByText('queue')).not.toBeInTheDocument()
  })
})
