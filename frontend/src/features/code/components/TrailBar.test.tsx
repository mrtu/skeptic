import { act, fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { Trail } from '../trail'
import { TrailBar } from './TrailBar'

const SHA = 'c0de000000000000000000000000000000000001'

describe('TrailBar', () => {
  it('disables back and forward at the ends and lists the entries', () => {
    const store = new Trail()
    const onGo = vi.fn()
    render(<TrailBar store={store} onGo={onGo} />)
    expect(screen.getByRole('button', { name: 'Back' })).toHaveProperty('disabled', true)
    expect(screen.getByRole('button', { name: 'Forward' })).toHaveProperty('disabled', true)

    act(() => {
      store.visit({ sha: SHA, path: 'a/A.java', line: 3 })
      store.visit({ sha: SHA, path: 'b/B.java', line: 7, label: '<b>B.run()</b>' })
    })
    const items = screen.getAllByRole('listitem')
    expect(items.map((li) => li.textContent)).toEqual(['A.java:3', '<b>B.run()</b>B.java:7'])
    // A hostile label stays text
    expect(document.querySelector('.code-trail b')).toBeNull()
    expect(screen.getByRole('button', { name: /B\.java:7/ }).getAttribute('aria-current')).toBe(
      'location',
    )
    expect(screen.getByRole('button', { name: 'Back' })).toHaveProperty('disabled', false)

    fireEvent.click(screen.getByRole('button', { name: 'Back' }))
    expect(onGo).toHaveBeenCalledWith({ sha: SHA, path: 'a/A.java', line: 3 })
    expect(screen.getByRole('button', { name: 'Forward' })).toHaveProperty('disabled', false)

    fireEvent.click(screen.getByRole('button', { name: /B\.java:7/ }))
    expect(onGo).toHaveBeenLastCalledWith(expect.objectContaining({ path: 'b/B.java' }))
    expect(store.getSnapshot().index).toBe(1)
  })
})
