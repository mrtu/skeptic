import { afterEach, describe, expect, it, vi } from 'vitest'
import { DEFAULT_LAYOUT, LEFT_RANGE, RIGHT_RANGE, readLayout, writeLayout } from './layout'
import { validateWorkspaceSearch } from './search'

describe('the workspace search (P9)', () => {
  it('keeps a file, a line in it, a finding and a tab', () => {
    expect(
      validateWorkspaceSearch({ file: 'a/B.java', line: '12', finding: '01JE0DFF', tab: 'symbol' }),
    ).toEqual({ file: 'a/B.java', line: 12, finding: '01JE0DFF', tab: 'symbol' })
  })

  it('drops what could leave the repository or is not a value it knows', () => {
    expect(validateWorkspaceSearch({ file: '../etc/passwd' })).toEqual({})
    expect(validateWorkspaceSearch({ file: '/etc/passwd' })).toEqual({})
    expect(validateWorkspaceSearch({ file: 'a//b' })).toEqual({})
    expect(validateWorkspaceSearch({ line: 3 })).toEqual({})
    expect(validateWorkspaceSearch({ file: 'a/B.java', line: -1 })).toEqual({ file: 'a/B.java' })
    expect(validateWorkspaceSearch({ finding: '<script>' })).toEqual({})
    expect(validateWorkspaceSearch({ tab: 'evil' })).toEqual({})
  })
})

describe('the pane layout, per browser', () => {
  afterEach(() => {
    window.localStorage.clear()
    vi.restoreAllMocks()
  })

  it('is read back as written, clamped to the ranges', () => {
    writeLayout('pr', { ...DEFAULT_LAYOUT, left: 300, right: 400, changedOnly: true })
    expect(readLayout('pr')).toEqual({
      ...DEFAULT_LAYOUT,
      left: 300,
      right: 400,
      changedOnly: true,
    })
    window.localStorage.setItem('skeptic.panes.pr', JSON.stringify({ left: 9000, right: 1 }))
    expect(readLayout('pr')).toMatchObject({ left: LEFT_RANGE.max, right: RIGHT_RANGE.min })
  })

  it('falls back to the defaults on anything unreadable or a storage that throws', () => {
    window.localStorage.setItem('skeptic.panes.pr', '{not json')
    expect(readLayout('pr')).toEqual(DEFAULT_LAYOUT)
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('blocked')
    })
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('blocked')
    })
    expect(readLayout('pr')).toEqual(DEFAULT_LAYOUT)
    expect(() => writeLayout('pr', DEFAULT_LAYOUT)).not.toThrow()
  })
})
