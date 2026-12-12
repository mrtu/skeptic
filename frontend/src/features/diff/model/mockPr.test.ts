import { describe, expect, it } from 'vitest'
import { ANNOTATION_MOCK_ITEMS } from '../../../mocks/annotations'
import { DIFF_MOCK_FILE_COUNT, diffMockFile, diffMockFindings } from '../../../mocks/diff'
import { annotationsByPath, DEFAULT_FILTER } from '../../annotations'
import { sideStart } from './hunks'
import { textFromHunks } from './text'
import { placeZones } from './zones'

// The 40-file mock PR must be a real diff, or the UI tests built on it prove little
const files = Array.from({ length: DIFF_MOCK_FILE_COUNT }, (_, i) => diffMockFile(i))

describe('the 40-file mock PR', () => {
  it.each(files.map((f, i) => [i, f] as const).filter(([, f]) => !f.changed.binary))(
    'file %i has hunks whose headers match their lines and the files',
    (_, file) => {
      for (const hunk of file.diff.hunks) {
        const baseLines = hunk.lines.filter((l) => l.kind !== 'ADDED')
        const headLines = hunk.lines.filter((l) => l.kind !== 'REMOVED')
        expect(baseLines).toHaveLength(hunk.baseCount)
        expect(headLines).toHaveLength(hunk.headCount)
        if (baseLines.length > 0)
          expect(baseLines[0].baseLine).toBe(sideStart(hunk.baseStart, hunk.baseCount))
        if (headLines.length > 0)
          expect(headLines[0].headLine).toBe(sideStart(hunk.headStart, hunk.headCount))
      }
      const rebuilt = textFromHunks(file.diff.hunks)
      rebuilt.original.split('\n').forEach((line, i) => {
        if (line !== '') expect(file.base?.[i]).toBe(line)
      })
      rebuilt.modified.split('\n').forEach((line, i) => {
        if (line !== '') expect(file.head?.[i]).toBe(line)
      })
      const added = file.diff.hunks.flatMap((h) => h.lines).filter((l) => l.kind === 'ADDED')
      expect(file.changed.additions).toBe(added.length)
    },
  )

  it('anchors all but one finding on changed lines', () => {
    const unplaced = diffMockFindings.filter((finding) => {
      const path = finding.anchors[0].path
      const file = files.find((f) => f.changed.path === path)!
      const own = ANNOTATION_MOCK_ITEMS.filter((a) => a.id === `finding:${finding.key}`)
      const placed = placeZones(file.diff.hunks, annotationsByPath(own, DEFAULT_FILTER).get(path)!)
      return placed.unplaced.some((item) => item.target === 0)
    })
    expect(unplaced.map((f) => f.fileId)).toEqual(['18340-S6'])
  })
})
