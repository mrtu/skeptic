import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor } from '@testing-library/react'
import { describe, it, expect } from 'vitest'
import { Feature } from './Feature'

function renderWithClient(ui: React.ReactElement) {
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: {
        retry: false,
      },
    },
  })
  return render(<QueryClientProvider client={queryClient}>{ui}</QueryClientProvider>)
}

describe('Feature component', () => {
  it('renders children when feature flag is enabled', async () => {
    renderWithClient(
      <Feature name="example-feature">
        <div>Feature content</div>
      </Feature>,
    )

    await waitFor(() => {
      expect(screen.getByText('Feature content')).toBeTruthy()
    })
  })

  it('does not render children when feature flag is disabled', async () => {
    renderWithClient(
      <Feature name="disabled-feature">
        <div>Feature content</div>
      </Feature>,
    )

    await waitFor(() => {
      expect(screen.queryByText('Feature content')).toBeNull()
    })
  })

  it('does not render children when feature flag does not exist', async () => {
    renderWithClient(
      <Feature name="non-existent-feature">
        <div>Feature content</div>
      </Feature>,
    )

    await waitFor(() => {
      expect(screen.queryByText('Feature content')).toBeNull()
    })
  })
})
