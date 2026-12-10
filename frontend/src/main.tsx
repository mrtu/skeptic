import { createRouter } from '@tanstack/react-router'
import { routeTree } from './routeTree.gen'
import './styles/tokens.css'
import './styles/base.css'
import './styles/shell.css'
import './styles/legacy.css'
import './ui/ui.css'
import { renderApp } from './ui/bootstrap'

const router = createRouter({ routeTree })

declare module '@tanstack/react-router' {
  interface Register {
    router: typeof router
  }
}

// Sets the theme, then renders (src/ui/bootstrap.tsx)
void renderApp(router, document.getElementById('root')!)
