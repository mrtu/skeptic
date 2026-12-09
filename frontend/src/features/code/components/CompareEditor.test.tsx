import { screen } from '@testing-library/react'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { CODE_MOCK_SHA, RESOLVER_PATH, codeHandlers } from '../../../mocks/code'
import { renderWithQueries } from '../../diff/testing'

// Monaco cannot load in happy-dom: the diff editor is a stand-in that shows what it was given
vi.mock('../../../monaco/setup', () => ({}))
vi.mock('@monaco-editor/react', () => ({
  DiffEditor: ({ original, modified }: { original: string; modified: string }) => (
    <div data-testid="diff" data-original={original} data-modified={modified} />
  ),
}))

const { default: CompareEditor } = await import('./CompareEditor')

const server = setupServer(...codeHandlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

describe('CompareEditor', () => {
  it('compares the file with its content at the base', async () => {
    renderWithQueries(
      <CompareEditor base={CODE_MOCK_SHA} sha={CODE_MOCK_SHA} path={RESOLVER_PATH} content="new" />,
    )
    const diff = await screen.findByTestId('diff')
    expect(diff.dataset.original).toContain('public class ExperimentResolver')
    expect(screen.getByText('c0de000000 on the left, c0de000000 on the right.')).toBeTruthy()
  })

  it('says the path is not at the base without claiming why (UI4-5)', async () => {
    // A renamed or moved file is a 404 at the base just as a new one is
    renderWithQueries(
      <CompareEditor base={CODE_MOCK_SHA} sha={CODE_MOCK_SHA} path="a/Moved.java" content="new" />,
    )
    const diff = await screen.findByTestId('diff')
    expect(diff.dataset.original).toBe('')
    expect(
      screen.getByText('There is no file at this path at c0de000000, so the left side is empty.'),
    ).toBeTruthy()
    expect(screen.queryByText(/new/)).toBeNull()
  })
})
