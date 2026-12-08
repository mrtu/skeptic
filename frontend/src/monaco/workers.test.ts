import { describe, expect, it } from 'vitest'
import { languageOf } from '../features/diff/model/placements'
import { workerKind } from './workers'

describe('workerKind', () => {
  it('gives each language service its own worker', () => {
    expect(workerKind('json')).toBe('json')
    expect(workerKind('css')).toBe('css')
    expect(workerKind('scss')).toBe('css')
    expect(workerKind('less')).toBe('css')
    expect(workerKind('html')).toBe('html')
    expect(workerKind('handlebars')).toBe('html')
    expect(workerKind('razor')).toBe('html')
    expect(workerKind('typescript')).toBe('typescript')
    expect(workerKind('javascript')).toBe('typescript')
  })

  it('uses the editor worker for anything else', () => {
    expect(workerKind('editorWorkerService')).toBe('editor')
    expect(workerKind('java')).toBe('editor')
  })

  it('has a worker for every language the diff opens with a language service', () => {
    for (const path of ['a.ts', 'a.tsx', 'a.js', 'a.css', 'a.html', 'a.json']) {
      expect(workerKind(languageOf(path)), path).not.toBe('editor')
    }
  })
})
