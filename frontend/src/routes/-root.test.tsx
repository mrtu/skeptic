// The app shell mounted with stub screens: header, navigation, theme switch, PR input and global shortcuts
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import {
  createMemoryHistory,
  createRoute,
  createRouter,
  RouterProvider,
  type AnyRoute,
} from '@tanstack/react-router'
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { setThemeChoice, THEME_STORAGE_KEY } from '../ui/theme'
import { Route as RootRoute } from './__root'

function mountShell(at = '/') {
  const root = RootRoute as unknown as AnyRoute
  const page = (path: string, text: string) =>
    createRoute({ getParentRoute: () => root, path, component: () => <p>{text}</p> })
  const routeTree = root.addChildren([
    page('/', 'queue screen'),
    page('/jobs', 'jobs screen'),
    page('/prs/$number', 'pr screen'),
  ])
  const history = createMemoryHistory({ initialEntries: [at] })
  const router = createRouter({ routeTree, history })
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return { router, history }
}

function press(key: string, init: KeyboardEventInit = {}) {
  act(() => {
    fireEvent.keyDown(document.activeElement ?? document.body, { key, ...init })
  })
}

beforeEach(() => {
  window.localStorage.clear()
  setThemeChoice('system')
})

afterEach(() => {
  window.localStorage.clear()
})

describe('the app shell', () => {
  it('has the mark, Queue and Jobs, the PR input, the theme switch and the shortcut list', async () => {
    mountShell()
    expect(await screen.findByText('queue screen')).toBeInTheDocument()
    const header = screen.getByRole('banner')
    expect(within(header).getByRole('link', { name: 'Skeptic, the queue' })).toBeInTheDocument()
    const nav = within(header).getByRole('navigation', { name: 'Main' })
    expect(
      within(nav)
        .getAllByRole('link')
        .map((a) => a.textContent),
    ).toEqual(['Queue', 'Jobs'])
    expect(within(header).queryByText(/Monaco/)).not.toBeInTheDocument()
    expect(within(header).getByRole('textbox', { name: 'PR number or GitHub URL' })).toBeVisible()
    expect(within(header).getByRole('button', { name: 'Theme: System' })).toBeInTheDocument()
    expect(within(header).getByRole('button', { name: 'Keyboard shortcuts' })).toBeInTheDocument()
  })

  it('switches the theme from its menu and remembers it', async () => {
    mountShell()
    const toggle = await screen.findByRole('button', { name: 'Theme: System' })
    fireEvent.keyDown(toggle, { key: 'Enter' })
    const menu = await screen.findByRole('menu')
    fireEvent.click(within(menu).getByRole('menuitemradio', { name: 'Dark' }))
    expect(document.documentElement.dataset.theme).toBe('dark')
    expect(window.localStorage.getItem(THEME_STORAGE_KEY)).toBe('dark')
    expect(await screen.findByRole('button', { name: 'Theme: Dark' })).toBeInTheDocument()
  })

  it('⇧D cycles the theme', async () => {
    mountShell()
    await screen.findByText('queue screen')
    press('D', { shiftKey: true })
    expect(window.localStorage.getItem(THEME_STORAGE_KEY)).toBe('light')
    press('D', { shiftKey: true })
    expect(document.documentElement.dataset.theme).toBe('dark')
  })

  it('? lists every registered shortcut', async () => {
    mountShell()
    await screen.findByText('queue screen')
    press('?', { shiftKey: true })
    const dialog = await screen.findByRole('dialog', { name: 'Keyboard shortcuts' })
    for (const description of [
      'Show keyboard shortcuts',
      'Go to the queue',
      'Go to jobs',
      'Open a PR by number or URL',
      'Switch theme: System, Light, Dark',
    ]) {
      expect(within(dialog).getByText(description)).toBeInTheDocument()
    }
    expect(within(dialog).getByRole('img', { name: 'g then q' })).toBeInTheDocument()
  })

  it('g j and g q navigate', async () => {
    const { history } = mountShell()
    await screen.findByText('queue screen')
    press('g')
    press('j')
    expect(await screen.findByText('jobs screen')).toBeInTheDocument()
    expect(history.location.pathname).toBe('/jobs')
    press('g')
    press('q')
    expect(await screen.findByText('queue screen')).toBeInTheDocument()
  })

  it('/ focuses the PR input, which opens the PR, and keys typed there are text', async () => {
    const { history } = mountShell()
    await screen.findByText('queue screen')
    press('/')
    const input = screen.getByRole('textbox', { name: 'PR number or GitHub URL' })
    expect(input).toHaveFocus()
    // g j typed in the input does not navigate
    press('g')
    press('j')
    expect(history.location.pathname).toBe('/')
    fireEvent.change(input, { target: { value: '#18315' } })
    fireEvent.submit(input.closest('form')!)
    await waitFor(() => expect(history.location.pathname).toBe('/prs/18315'))
    expect(await screen.findByText('pr screen')).toBeInTheDocument()
  })

  it('says what it takes when the input is not a PR', async () => {
    const { history } = mountShell()
    const input = await screen.findByRole('textbox', { name: 'PR number or GitHub URL' })
    fireEvent.change(input, { target: { value: 'https://evil.example/pull/1' } })
    fireEvent.submit(input.closest('form')!)
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Enter a PR number or its GitHub URL',
    )
    expect(input).toHaveAttribute('aria-invalid', 'true')
    expect(history.location.pathname).toBe('/')
  })
})
