import { createContext, useContext, useEffect, useRef, useSyncExternalStore } from 'react'

/**
 * Keyboard shortcuts (UX §1.7). Keys are written as steps separated by spaces, a sequence such as `g q`, and each
 * step is a key with optional modifiers joined by `+`: `?`, `/`, `j`, `shift+d`, `meta+enter`, `escape`. Letters
 * are lower case, the shifted letter is `shift+<letter>`, and a shifted symbol is the symbol itself (`?`, not
 * `shift+/`).
 */

/** The scope of the shortcuts that work on every screen. Others are a screen's or a pane's own. */
export const GLOBAL_SCOPE = 'global'

/** How long the next key of a sequence is awaited. */
export const SEQUENCE_TIMEOUT_MS = 1500

const MODIFIERS = ['ctrl', 'alt', 'shift', 'meta'] as const
type Modifier = (typeof MODIFIERS)[number]

export interface ShortcutOptions {
  /** `global` unless set. A key may be taken once per scope, and a screen's key never shadows a global one. */
  scope?: string
  /** What it does, for the `?` list. */
  description: string
  /** Off while false, as if not registered. */
  enabled?: boolean
}

export interface ShortcutEntry {
  keys: string
  scope: string
  description: string
}

interface Registered extends ShortcutEntry {
  handler: (event: KeyboardEvent) => void
}

export class ShortcutConflictError extends Error {
  constructor(keys: string, scope: string, other: ShortcutEntry) {
    super(
      `Shortcut ${keys} in ${scope} conflicts with ${other.keys} in ${other.scope} (${other.description})`,
    )
    this.name = 'ShortcutConflictError'
  }
}

function normaliseStep(step: string): string {
  const parts = step.split('+')
  if (parts.some((p) => p === '')) throw new Error(`Malformed shortcut ${step}`)
  const key = parts.pop()?.toLowerCase() ?? ''
  const mods = new Set(parts.map((p) => p.toLowerCase()))
  for (const mod of mods) {
    if (!(MODIFIERS as readonly string[]).includes(mod)) {
      throw new Error(`Unknown modifier ${mod} in shortcut ${step}`)
    }
  }
  return [...MODIFIERS.filter((m) => mods.has(m)), key].join('+')
}

/** The canonical form: modifiers in a fixed order, lower case, single spaces. */
export function normaliseKeys(keys: string): string {
  const steps = keys.trim().split(/\s+/)
  if (steps.length === 0 || steps[0] === '') throw new Error('Empty shortcut')
  return steps.map(normaliseStep).join(' ')
}

const NAMED: Record<string, string> = {
  enter: 'Enter',
  escape: 'Esc',
  arrowup: '↑',
  arrowdown: '↓',
  arrowleft: '←',
  arrowright: '→',
  backspace: '⌫',
  tab: 'Tab',
  ' ': 'Space',
}

const SYMBOLS: Record<Modifier, string> = { ctrl: '⌃', alt: '⌥', shift: '⇧', meta: '⌘' }
const SPOKEN: Record<Modifier, string> = {
  ctrl: 'Control',
  alt: 'Option',
  shift: 'Shift',
  meta: 'Command',
}

export interface KeyStep {
  /** As drawn: `⇧D`, `g`, `Esc`. */
  symbol: string
  /** As read: "Shift D". */
  spoken: string
}

export function splitKeys(keys: string): KeyStep[] {
  return normaliseKeys(keys)
    .split(' ')
    .map((step) => {
      const parts = step.split('+')
      const key = parts.pop() ?? ''
      const mods = parts.filter((p): p is Modifier => (MODIFIERS as readonly string[]).includes(p))
      const named = NAMED[key] ?? (key.length > 1 ? key.toUpperCase() : key)
      const shown = mods.includes('shift') && key.length === 1 ? key.toUpperCase() : named
      return {
        symbol: mods.map((m) => SYMBOLS[m]).join('') + shown,
        spoken: [...mods.map((m) => SPOKEN[m]), shown].join(' '),
      }
    })
}

/** "g then q", "Shift D". */
export function describeKeys(keys: string): string {
  return splitKeys(keys)
    .map((s) => s.spoken)
    .join(' then ')
}

/** The step a key event makes, or undefined for a lone modifier. */
export function eventStep(event: KeyboardEvent): string | undefined {
  if (['Shift', 'Control', 'Alt', 'Meta', 'CapsLock', 'Dead'].includes(event.key)) return undefined
  const key = event.key.toLowerCase()
  // Shift counts for letters and named keys. For a symbol it is part of the symbol (`?` is Shift and /)
  const shiftMatters = /^[a-z]$/.test(key) || event.key.length > 1
  const mods: Modifier[] = []
  if (event.ctrlKey) mods.push('ctrl')
  if (event.altKey) mods.push('alt')
  if (event.shiftKey && shiftMatters) mods.push('shift')
  if (event.metaKey) mods.push('meta')
  return [...mods, key].join('+')
}

/**
 * Where typing is text, not commands: inputs, text areas, selects, editable content, the Monaco and CodeMirror
 * editors, and open menus. Shortcuts other than Escape are ignored there.
 */
const TEXT_TARGETS = [
  'input',
  'textarea',
  'select',
  '[contenteditable]:not([contenteditable="false"])',
  '.monaco-editor',
  '.cm-editor',
  '[role="menu"]',
  '[role="listbox"]',
].join(', ')

export function isTextTarget(target: EventTarget | null): boolean {
  return target instanceof Element && target.closest(TEXT_TARGETS) !== null
}

/** The shortcuts of the app and the one keydown listener that runs them. */
export class ShortcutRegistry {
  private readonly entries: Registered[] = []
  private readonly listeners = new Set<() => void>()
  private snapshot: readonly ShortcutEntry[] = []
  private pending: string | undefined
  private pendingTimer: ReturnType<typeof setTimeout> | undefined
  private detach: (() => void) | undefined

  /**
   * Adds a shortcut and returns its removal. Throws `ShortcutConflictError` when the keys are taken in the same
   * scope or the global one, or when one is a prefix of the other's sequence (`g` against `g q`).
   */
  register(
    keys: string,
    handler: (event: KeyboardEvent) => void,
    options: ShortcutOptions,
  ): () => void {
    const scope = options.scope ?? GLOBAL_SCOPE
    const normal = normaliseKeys(keys)
    const clash = this.entries.find(
      (e) =>
        (e.scope === scope || e.scope === GLOBAL_SCOPE || scope === GLOBAL_SCOPE) &&
        (e.keys === normal || e.keys.startsWith(`${normal} `) || normal.startsWith(`${e.keys} `)),
    )
    if (clash) throw new ShortcutConflictError(normal, scope, clash)
    const entry: Registered = { keys: normal, scope, description: options.description, handler }
    this.entries.push(entry)
    this.changed()
    return () => {
      const at = this.entries.indexOf(entry)
      if (at >= 0) {
        this.entries.splice(at, 1)
        this.changed()
      }
    }
  }

  /** Every shortcut, in the order registered. Stable between changes (for `useSyncExternalStore`). */
  list = (): readonly ShortcutEntry[] => this.snapshot

  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener)
    return () => {
      this.listeners.delete(listener)
    }
  }

  /** Listens for keys on `target`. Returns the detach. Attaching again moves the listener. */
  attach(target: Document | HTMLElement = document): () => void {
    this.detach?.()
    const listener = (event: Event) => this.handle(event as KeyboardEvent)
    target.addEventListener('keydown', listener)
    this.detach = () => {
      target.removeEventListener('keydown', listener)
      this.detach = undefined
    }
    return this.detach
  }

  get attached(): boolean {
    return this.detach !== undefined
  }

  /** Runs the shortcut the event completes, if any. Public for tests. */
  handle(event: KeyboardEvent): void {
    if (event.defaultPrevented || event.isComposing) return
    const step = eventStep(event)
    if (!step) return
    if (step !== 'escape') {
      if (isTextTarget(event.target)) return
      // A modal dialog owns the keyboard: its own controls and Escape only
      if (typeof document !== 'undefined' && document.querySelector('dialog[open]')) return
    }
    const tried = this.pending ? [`${this.pending} ${step}`, step] : [step]
    this.clearPending()
    for (const candidate of tried) {
      const exact = this.entries.find((e) => e.keys === candidate)
      if (exact) {
        event.preventDefault()
        exact.handler(event)
        return
      }
      if (this.entries.some((e) => e.keys.startsWith(`${candidate} `))) {
        event.preventDefault()
        this.pending = candidate
        this.pendingTimer = setTimeout(() => this.clearPending(), SEQUENCE_TIMEOUT_MS)
        return
      }
    }
  }

  private clearPending() {
    if (this.pendingTimer) clearTimeout(this.pendingTimer)
    this.pendingTimer = undefined
    this.pending = undefined
  }

  private changed() {
    this.snapshot = this.entries.map(({ keys, scope, description }) => ({
      keys,
      scope,
      description,
    }))
    this.listeners.forEach((listener) => listener())
  }
}

/** The app's registry. Its listener is on `document` from the first registration. */
export const shortcuts = new ShortcutRegistry()

export const ShortcutRegistryContext = createContext<ShortcutRegistry>(shortcuts)

/**
 * Registers a shortcut while the component is mounted (UX §1.7). The handler may change between renders without
 * registering again. A conflict throws, so a test over the screen catches it.
 */
export function useShortcut(
  keys: string,
  handler: (event: KeyboardEvent) => void,
  options: ShortcutOptions,
): void {
  const registry = useContext(ShortcutRegistryContext)
  const handlerRef = useRef(handler)
  useEffect(() => {
    handlerRef.current = handler
  })
  const { scope, description, enabled = true } = options
  useEffect(() => {
    if (!enabled) return
    if (!registry.attached && typeof document !== 'undefined') registry.attach(document)
    return registry.register(keys, (event) => handlerRef.current(event), { scope, description })
  }, [registry, keys, scope, description, enabled])
}

/** Every registered shortcut, kept current. */
export function useShortcutList(): readonly ShortcutEntry[] {
  const registry = useContext(ShortcutRegistryContext)
  return useSyncExternalStore(registry.subscribe, registry.list)
}
