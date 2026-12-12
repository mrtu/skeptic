import { act, fireEvent, render, renderHook } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cursorAt, useDiffCursor } from './useDiffCursor'

// The centre pane as the workspace draws it: a unified row, a split row, and a focused editor with its cursor line
function centre(html: string): HTMLElement {
  const box = document.createElement('div')
  box.innerHTML = `<div class="ws-pane-centre">${html}</div>`
  document.body.append(box)
  return box
}
afterEach(() => {
  document.body.innerHTML = ''
})

describe('where a click in the centre pane is', () => {
  it('reads a unified row’s head line, or its base line for a removed one', () => {
    const box = centre(`
      <section data-path="a/B.java"><table><tbody>
        <tr class="light-diff-line added"><td class="ln"></td><td class="ln">12</td><td class="code" id="added">x</td></tr>
        <tr class="light-diff-line removed"><td class="ln">7</td><td class="ln"></td><td class="code" id="removed">y</td></tr>
      </tbody></table></section>`)
    expect(cursorAt(box.querySelector('#added'))).toEqual({
      path: 'a/B.java',
      line: 12,
      side: 'HEAD',
    })
    expect(cursorAt(box.querySelector('#removed'))).toEqual({
      path: 'a/B.java',
      line: 7,
      side: 'BASE',
    })
  })

  it('reads the half of a split row that was clicked', () => {
    const box = centre(`
      <section data-path="a/B.java"><table><tbody>
        <tr class="light-diff-line">
          <td class="ln">40</td><td class="mark"></td><td class="marker">-</td><td class="code" id="left">old</td>
          <td class="ln">44</td><td class="mark"></td><td class="marker">+</td><td class="code" id="right">new</td>
        </tr>
      </tbody></table></section>`)
    expect(cursorAt(box.querySelector('#left'))).toEqual({
      path: 'a/B.java',
      line: 40,
      side: 'BASE',
    })
    expect(cursorAt(box.querySelector('#right'))).toEqual({
      path: 'a/B.java',
      line: 44,
      side: 'HEAD',
    })
  })

  it('reads a focused editor’s cursor line, the original side as the base', () => {
    const box = centre(`
      <section data-path="a/B.java">
        <div class="original"><div class="monaco-editor"><div class="active-line-number">3</div><div id="base">t</div></div></div>
        <div class="modified"><div class="monaco-editor"><div class="active-line-number">9</div><div id="head">t</div></div></div>
      </section>`)
    expect(cursorAt(box.querySelector('#head'))).toEqual({
      path: 'a/B.java',
      line: 9,
      side: 'HEAD',
    })
    expect(cursorAt(box.querySelector('#base'))).toEqual({
      path: 'a/B.java',
      line: 3,
      side: 'BASE',
    })
  })

  it('reads the file opened read-only from the URL’s path', () => {
    const box = centre(`<div class="unchanged-file"><div class="monaco-editor">
      <div class="active-line-number">21</div><div id="code">t</div></div></div>`)
    expect(cursorAt(box.querySelector('#code'), 'c/D.java')).toEqual({
      path: 'c/D.java',
      line: 21,
      side: 'HEAD',
    })
  })

  it('ignores anything outside the centre pane, and rows without a number', () => {
    const outside = document.createElement('div')
    outside.innerHTML = `<section data-path="a/B.java"><table><tbody><tr class="light-diff-line">
      <td class="ln"></td><td class="ln">3</td><td class="code" id="x">x</td></tr></tbody></table></section>`
    document.body.append(outside)
    expect(cursorAt(outside.querySelector('#x'))).toBeUndefined()
    const box = centre(`<section data-path="a/B.java"><table><tbody>
      <tr class="light-diff-line"><td class="ln"></td><td class="ln"></td><td class="code" id="y">x</td></tr>
    </tbody></table></section>`)
    expect(cursorAt(box.querySelector('#y'))).toBeUndefined()
    expect(cursorAt(null)).toBeUndefined()
  })
})

describe('following the cursor', () => {
  it('reports a click on a line and a key that moves the editor, once per place', async () => {
    const onCursor = vi.fn()
    renderHook(() => useDiffCursor(onCursor))
    const { container } = render(
      <div className="ws-pane-centre">
        <section data-path="a/B.java">
          <div className="monaco-editor">
            <div className="active-line-number">5</div>
            <textarea aria-label="editor" />
          </div>
        </section>
      </div>,
    )
    const editor = container.querySelector('textarea')!
    await act(async () => {
      fireEvent.click(editor)
    })
    expect(onCursor).toHaveBeenLastCalledWith({ path: 'a/B.java', line: 5, side: 'HEAD' })
    // A key that leaves the cursor where it was says nothing new
    await act(async () => {
      fireEvent.keyUp(editor, { key: 'Shift' })
    })
    expect(onCursor).toHaveBeenCalledTimes(1)
    container.querySelector('.active-line-number')!.textContent = '6'
    await act(async () => {
      fireEvent.keyUp(editor, { key: 'ArrowDown' })
    })
    expect(onCursor).toHaveBeenLastCalledWith({ path: 'a/B.java', line: 6, side: 'HEAD' })
  })

  it('leaves a click on a zone or a button under a line to that zone', async () => {
    const onCursor = vi.fn()
    renderHook(() => useDiffCursor(onCursor))
    const { container } = render(
      <div className="ws-pane-centre">
        <section data-path="a/B.java">
          <table>
            <tbody>
              <tr className="light-diff-line">
                <td className="ln" />
                <td className="ln">4</td>
                <td className="code">
                  <button type="button">Open finding</button>
                </td>
              </tr>
              <tr className="light-diff-zone">
                <td>
                  <div className="diff-zone">a finding</div>
                </td>
              </tr>
            </tbody>
          </table>
        </section>
      </div>,
    )
    await act(async () => {
      fireEvent.click(container.querySelector('button')!)
      fireEvent.click(container.querySelector('.diff-zone')!)
    })
    expect(onCursor).not.toHaveBeenCalled()
    await act(async () => {
      fireEvent.click(container.querySelector('td.code')!)
    })
    expect(onCursor).toHaveBeenCalledWith({ path: 'a/B.java', line: 4, side: 'HEAD' })
  })
})
