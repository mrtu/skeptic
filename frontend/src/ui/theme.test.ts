import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  currentTheme,
  cycleThemeChoice,
  initTheme,
  nextThemeChoice,
  onThemeChange,
  readThemeChoice,
  setThemeChoice,
  THEME_STORAGE_KEY,
} from './theme'

/** A `matchMedia` that answers dark or light, and can flip later. */
function fakeMedia(dark: boolean) {
  const listeners = new Set<() => void>()
  const query = {
    matches: dark,
    addEventListener: (_: string, l: () => void) => listeners.add(l),
    removeEventListener: (_: string, l: () => void) => listeners.delete(l),
  }
  vi.spyOn(window, 'matchMedia').mockImplementation(() => query as unknown as MediaQueryList)
  return {
    flip(next: boolean) {
      query.matches = next
      listeners.forEach((l) => l())
    },
  }
}

beforeEach(() => {
  window.localStorage.clear()
  delete document.documentElement.dataset.theme
})

afterEach(() => {
  vi.restoreAllMocks()
})

describe('the theme choice', () => {
  it('is System when nothing is stored', () => {
    expect(readThemeChoice()).toBe('system')
  })

  it('persists in localStorage and is read back', () => {
    fakeMedia(false)
    setThemeChoice('dark')
    expect(window.localStorage.getItem(THEME_STORAGE_KEY)).toBe('dark')
    expect(readThemeChoice()).toBe('dark')
    expect(initTheme()).toBe('dark')
    expect(document.documentElement.dataset.theme).toBe('dark')
    expect(document.documentElement.dataset.themeChoice).toBe('dark')
  })

  it('ignores a stored value it does not know', () => {
    window.localStorage.setItem(THEME_STORAGE_KEY, 'sepia')
    expect(readThemeChoice()).toBe('system')
  })

  it('falls back to System when storage throws on read', () => {
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('denied', 'SecurityError')
    })
    expect(readThemeChoice()).toBe('system')
  })

  it('still applies a choice when storage throws on write', () => {
    fakeMedia(false)
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('full', 'QuotaExceededError')
    })
    setThemeChoice('dark')
    expect(document.documentElement.dataset.theme).toBe('dark')
    expect(currentTheme()).toBe('dark')
  })

  it('follows the system setting under System, and not under an explicit choice', () => {
    const media = fakeMedia(false)
    setThemeChoice('system')
    expect(document.documentElement.dataset.theme).toBe('light')
    media.flip(true)
    // initTheme subscribed in an earlier test or here: either way the system change is followed
    initTheme()
    expect(document.documentElement.dataset.theme).toBe('dark')
    setThemeChoice('light')
    media.flip(true)
    expect(document.documentElement.dataset.theme).toBe('light')
  })

  it('tells listeners about every change', () => {
    fakeMedia(false)
    const seen: string[] = []
    const off = onThemeChange(() => seen.push(currentTheme()))
    setThemeChoice('dark')
    setThemeChoice('light')
    off()
    setThemeChoice('dark')
    expect(seen).toEqual(['dark', 'light'])
  })

  it('follows a choice made in another tab (UX6-9)', () => {
    fakeMedia(false)
    initTheme()
    setThemeChoice('light')
    // Another tab wrote the choice: this tab hears a storage event, never its own write
    window.localStorage.setItem(THEME_STORAGE_KEY, 'dark')
    window.dispatchEvent(
      new StorageEvent('storage', { key: THEME_STORAGE_KEY, newValue: 'dark', oldValue: 'light' }),
    )
    expect(document.documentElement.dataset.theme).toBe('dark')
    expect(document.documentElement.dataset.themeChoice).toBe('dark')
    // Other keys leave it alone
    window.localStorage.setItem(THEME_STORAGE_KEY, 'light')
    window.dispatchEvent(new StorageEvent('storage', { key: 'skeptic.layout', newValue: 'x' }))
    expect(document.documentElement.dataset.theme).toBe('dark')
  })

  it('cycles System, Light, Dark', () => {
    expect(nextThemeChoice('system')).toBe('light')
    expect(nextThemeChoice('light')).toBe('dark')
    expect(nextThemeChoice('dark')).toBe('system')
    fakeMedia(false)
    setThemeChoice('light')
    expect(cycleThemeChoice()).toBe('dark')
    expect(document.documentElement.dataset.theme).toBe('dark')
  })
})
