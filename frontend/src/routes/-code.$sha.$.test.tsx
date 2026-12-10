// The code route mounted whole: where its navigations go. The `-` keeps this file out of the route tree
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
  type AnyRoute,
} from '@tanstack/react-router'
import { act, render, screen, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { CodeScreenProps } from '../features/code'

const SHA = 'c0de000000000000000000000000000000000001'
const BASE = 'ba5e000000000000000000000000000000000001'

/** The props the route gives the screen. The screen itself is tested on its own. */
const shown = vi.hoisted(() => ({ props: undefined as CodeScreenProps | undefined }))

vi.mock('../features/code', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../features/code')>()),
  CodeScreen: (props: CodeScreenProps) => {
    shown.props = props
    return <div data-testid="code-screen" data-path={props.path} data-base={props.base ?? ''} />
  },
}))

const { Route: CodeRoute } = await import('./code.$sha.$')

function mountCode(at: string) {
  const root = createRootRoute({ component: () => <Outlet /> })
  // As the generated route tree attaches it
  const code = CodeRoute.update({
    id: '/code/$sha/$',
    path: '/code/$sha/$',
    getParentRoute: () => root,
  } as never) as unknown as AnyRoute
  const pr = createRoute({
    getParentRoute: () => root,
    path: '/prs/$number',
    component: () => <div data-testid="pr-page" />,
  })
  const history = createMemoryHistory({ initialEntries: [at] })
  const router = createRouter({ routeTree: root.addChildren([code, pr]), history })
  render(<RouterProvider router={router} />)
  return { router, history }
}

beforeEach(() => {
  shown.props = undefined
})

describe('the code route', () => {
  it('takes the base to compare with from ?base= (UI4-5)', async () => {
    mountCode(`/code/${SHA}/a/B.java?base=${BASE}#L3`)
    const screenNode = await screen.findByTestId('code-screen')
    expect(screenNode.dataset.base).toBe(BASE)
    expect(shown.props?.line).toBe(3)
  })

  it('goes back to the PR page a trail entry names (UI4-4)', async () => {
    const { router } = mountCode(`/code/${SHA}/a/B.java`)
    await screen.findByTestId('code-screen')
    act(() =>
      shown.props!.onNavigate(
        { pr: 18340, sha: SHA, path: 'a/B.java', line: 7 },
        { replace: true },
      ),
    )
    await screen.findByTestId('pr-page')
    expect(router.state.location.pathname).toBe('/prs/18340')
  })

  it('takes the base a trail entry carries (N21-8)', async () => {
    const { router } = mountCode(`/code/${SHA}/a/B.java`)
    await screen.findByTestId('code-screen')
    act(() => shown.props!.onNavigate({ sha: SHA, path: 'a/C.java', line: 9, base: BASE }))
    await waitFor(() => expect(router.state.location.pathname).toBe(`/code/${SHA}/a/C.java`))
    expect(router.state.location.search).toEqual({ base: BASE })
  })

  it('keeps the base for a jump within the same commit', async () => {
    const { router } = mountCode(`/code/${SHA}/a/B.java?base=${BASE}`)
    await screen.findByTestId('code-screen')
    act(() => shown.props!.onNavigate({ sha: SHA, path: 'a/C.java', line: 9 }))
    await waitFor(() => expect(router.state.location.pathname).toBe(`/code/${SHA}/a/C.java`))
    expect(router.state.location.search).toEqual({ base: BASE })
  })
})
