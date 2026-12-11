import { useSyncExternalStore } from 'react'

/** What the user picked. System follows `prefers-color-scheme`. */
export type ThemeChoice = 'system' | 'light' | 'dark'

/** The theme in effect. */
export type ResolvedTheme = 'light' | 'dark'

export const THEME_CHOICES: readonly ThemeChoice[] = ['system', 'light', 'dark']

export const THEME_LABELS: Record<ThemeChoice, string> = {
  system: 'System',
  light: 'Light',
  dark: 'Dark',
}

/** The `localStorage` key, remembered per browser. `public/theme-boot.js` reads it too, before the first paint. */
export const THEME_STORAGE_KEY = 'skeptic.theme'

const DARK_QUERY = '(prefers-color-scheme: dark)'

function isChoice(value: unknown): value is ThemeChoice {
  return value === 'system' || value === 'light' || value === 'dark'
}

/** The stored choice, or System when there is none or storage is unavailable (private mode, blocked site data). */
export function readThemeChoice(): ThemeChoice {
  try {
    const value = window.localStorage.getItem(THEME_STORAGE_KEY)
    return isChoice(value) ? value : 'system'
  } catch {
    return 'system'
  }
}

/** Stores the choice. A storage that throws keeps the choice for this page only. */
function writeThemeChoice(choice: ThemeChoice): void {
  try {
    window.localStorage.setItem(THEME_STORAGE_KEY, choice)
  } catch {
    // The choice still applies until the page reloads
  }
}

function systemTheme(): ResolvedTheme {
  try {
    return window.matchMedia?.(DARK_QUERY).matches ? 'dark' : 'light'
  } catch {
    return 'light'
  }
}

export function resolveTheme(choice: ThemeChoice): ResolvedTheme {
  return choice === 'system' ? systemTheme() : choice
}

interface ThemeState {
  choice: ThemeChoice
  theme: ResolvedTheme
}

let state: ThemeState = { choice: 'system', theme: 'light' }
const listeners = new Set<() => void>()
let mediaQuery: MediaQueryList | undefined

function apply(choice: ThemeChoice): void {
  const theme = resolveTheme(choice)
  state = { choice, theme }
  const root = document.documentElement
  // The resolved theme always, so CSS, Monaco and tests read one attribute
  root.dataset.theme = theme
  root.dataset.themeChoice = choice
  listeners.forEach((listener) => listener())
}

function onSystemChange(): void {
  if (state.choice === 'system') apply('system')
}

/** A choice made in another tab of the app: this one follows it (UX6-9). */
function onStorage(event: StorageEvent): void {
  if (event.key !== THEME_STORAGE_KEY && event.key !== null) return
  const choice = readThemeChoice()
  if (choice !== state.choice) apply(choice)
}

let followingTabs = false

/**
 * Reads the stored choice and sets `<html data-theme>`. `main.tsx` calls it before the first render, and
 * `public/theme-boot.js` has already set the same theme before the first paint (UX6-8). Also follows the system
 * setting while the choice is System.
 */
export function initTheme(): ResolvedTheme {
  if (!mediaQuery) {
    try {
      mediaQuery = window.matchMedia?.(DARK_QUERY)
      mediaQuery?.addEventListener?.('change', onSystemChange)
    } catch {
      mediaQuery = undefined
    }
  }
  if (!followingTabs && typeof window !== 'undefined') {
    window.addEventListener('storage', onStorage)
    followingTabs = true
  }
  apply(readThemeChoice())
  return state.theme
}

export function setThemeChoice(choice: ThemeChoice): void {
  writeThemeChoice(choice)
  apply(choice)
}

/** System, then Light, then Dark, then System again (the `⇧D` shortcut). */
export function nextThemeChoice(choice: ThemeChoice): ThemeChoice {
  return THEME_CHOICES[(THEME_CHOICES.indexOf(choice) + 1) % THEME_CHOICES.length]
}

export function cycleThemeChoice(): ThemeChoice {
  const next = nextThemeChoice(state.choice)
  setThemeChoice(next)
  return next
}

export function currentTheme(): ResolvedTheme {
  return state.theme
}

export function currentThemeChoice(): ThemeChoice {
  return state.choice
}

/** Calls the listener after every change of choice or of the theme in effect. Returns the unsubscribe. */
export function onThemeChange(listener: () => void): () => void {
  listeners.add(listener)
  return () => {
    listeners.delete(listener)
  }
}

/** The choice and the theme in effect, for components. */
export function useTheme(): ThemeState {
  return useSyncExternalStore(onThemeChange, () => state)
}
