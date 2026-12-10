import { createRootRoute, Link, Outlet, useNavigate } from '@tanstack/react-router'
import { useRef, useState } from 'react'
import {
  cycleThemeChoice,
  IconButton,
  PrJump,
  ShortcutHelp,
  SkepticMark,
  ThemeMenu,
  TooltipProvider,
  useShortcut,
} from '../ui'

/**
 * The app shell (UX §1.1): one 44 px header with the mark, Queue and Jobs, the PR input, the theme switch and the
 * shortcut list, then the screen. The global shortcuts of UX §1.7 live here. The Monaco test route has no link:
 * it is reachable by its URL in dev builds.
 */
function AppShell() {
  const navigate = useNavigate()
  const [helpOpen, setHelpOpen] = useState(false)
  const prInput = useRef<HTMLInputElement>(null)

  useShortcut('?', () => setHelpOpen(true), { description: 'Show keyboard shortcuts' })
  useShortcut('g q', () => void navigate({ to: '/' }), { description: 'Go to the queue' })
  useShortcut('g j', () => void navigate({ to: '/jobs' }), { description: 'Go to jobs' })
  useShortcut('/', () => prInput.current?.focus(), { description: 'Open a PR by number or URL' })
  useShortcut('shift+d', () => cycleThemeChoice(), {
    description: 'Switch theme: System, Light, Dark',
  })

  return (
    <TooltipProvider>
      <div className="sk-app">
        <a className="sk-skip-link" href="#main">
          Skip to content
        </a>
        <header className="sk-header">
          <Link to="/" className="sk-brand" aria-label="Skeptic, the queue">
            <SkepticMark size={20} tooltip={false} />
            <span aria-hidden="true">Skeptic</span>
          </Link>
          <nav className="sk-nav" aria-label="Main">
            <Link to="/" className="sk-nav-link" activeOptions={{ exact: true }}>
              Queue
            </Link>
            <Link to="/jobs" className="sk-nav-link">
              Jobs
            </Link>
          </nav>
          <div className="sk-header-spacer" />
          <div className="sk-header-tools">
            <PrJump inputRef={prInput} />
            <ThemeMenu />
            <IconButton
              icon="question"
              label="Keyboard shortcuts"
              tooltipSide="bottom"
              onClick={() => setHelpOpen(true)}
            />
          </div>
        </header>
        <main id="main" className="sk-main">
          <Outlet />
        </main>
        <ShortcutHelp open={helpOpen} onClose={() => setHelpOpen(false)} />
      </div>
    </TooltipProvider>
  )
}

export const Route = createRootRoute({
  component: AppShell,
})
