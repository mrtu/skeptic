import { describe, expect, it } from 'vitest'
import type { ChangedFile } from '../types'
import { buildTree, filesInTreeOrder, type TreeNode } from './tree'

function file(path: string): ChangedFile {
  return { path, change: 'MODIFIED', additions: 1, deletions: 0, binary: false, viewed: false }
}

function shape(nodes: TreeNode[]): unknown[] {
  return nodes.map((node) =>
    node.type === 'dir' ? { [node.name]: shape(node.children) } : node.name,
  )
}

describe('buildTree', () => {
  it('folds single-child directory chains and lists directories first', () => {
    const tree = buildTree([
      file('README.md'),
      file('a/b/c/Z.java'),
      file('a/b/c/A.java'),
      file('a/b/d/X.java'),
      file('lib/Y.java'),
    ])
    expect(shape(tree)).toEqual([
      { 'a/b': [{ c: ['A.java', 'Z.java'] }, { d: ['X.java'] }] },
      { lib: ['Y.java'] },
      'README.md',
    ])
  })

  it('keeps full paths on directory and file nodes', () => {
    const [dir] = buildTree([file('a/b/c/A.java'), file('a/b/d/X.java')])
    expect(dir).toMatchObject({ type: 'dir', path: 'a/b' })
    const c = dir.type === 'dir' ? dir.children[0] : undefined
    expect(c).toMatchObject({ type: 'dir', path: 'a/b/c' })
    const leaf = c?.type === 'dir' ? c.children[0] : undefined
    expect(leaf).toMatchObject({ type: 'file', name: 'A.java', path: 'a/b/c/A.java' })
  })

  it('does not fold a directory that also holds files', () => {
    expect(shape(buildTree([file('a/F.java'), file('a/b/G.java')]))).toEqual([
      { a: [{ b: ['G.java'] }, 'F.java'] },
    ])
  })
})

describe('filesInTreeOrder', () => {
  it('walks the tree depth first', () => {
    const tree = buildTree([file('z.txt'), file('b/2.txt'), file('a/1.txt'), file('b/1.txt')])
    expect(filesInTreeOrder(tree).map((f) => f.path)).toEqual([
      'a/1.txt',
      'b/1.txt',
      'b/2.txt',
      'z.txt',
    ])
  })
})
