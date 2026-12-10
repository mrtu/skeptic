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

  it('allows the same key in two screens, but never over a global one', () => {
    registry.register('j', vi.fn(), { scope: 'queue', description: 'Next row' })
    registry.register('j', vi.fn(), { scope: 'pr', description: 'Next file' })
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

  it('ignores keys while a modal dialog is open', () => {
    const typed = vi.fn()
    registry.register('j', typed, { description: 'Next' })
    document.body.innerHTML = '<dialog open><p>x</p></dialog>'
    press('j')
    expect(typed).not.toHaveBeenCalled()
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

  it('a second screen taking the same key in the same scope fails loudly', () => {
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
