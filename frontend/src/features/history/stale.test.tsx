// The history goes stale with every change it records (wave THR review, T7-4): an edit, an undo or an export, and a
// message, an accept, a reject or a reply's end, not only a rollback
import { QueryClient } from '@tanstack/react-query'
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { THREAD_FINDING_KEY } from '../../mocks/findings'
import { TooltipProvider } from '../../ui'
import { threadChanged } from '../thread/hooks'
import { FindingDetail } from '../thread'
import { activityKey, eventsKey } from './keys'
import { renderWithClient, useHistoryServer, WithFindings } from './test-utils'

const PR = 18287
const { reads } = useHistoryServer()

const eventReads = () =>
  reads.filter((r) => r.startsWith(`/api/findings/${THREAD_FINDING_KEY}/events`))

describe('the history goes stale', () => {
  it('when the user edits the finding with its timeline open', async () => {
    renderWithClient(
      <TooltipProvider>
        <WithFindings pr={PR}>
          {(findings) => (
            <FindingDetail
              pr={PR}
              finding={findings.find((f) => f.key === THREAD_FINDING_KEY)!}
              onBack={() => {}}
              initialTab="timeline"
            />
          )}
        </WithFindings>
      </TooltipProvider>,
    )
    await screen.findByRole('list', { name: 'Timeline' })
    const before = eventReads().length
    const detail = document.querySelector<HTMLElement>('.thr-detail')!
    fireEvent.click(within(detail).getByText('Finding text, anchors and edits'))
    fireEvent.change(within(detail).getByRole('combobox', { name: /Severity/ }), {
      target: { value: 'NIT' },
    })
    await waitFor(() => expect(eventReads().length).toBeGreaterThan(before))
  })

  it('when the thread changes: the finding’s events and the PR’s activity', () => {
    const client = new QueryClient()
    const invalidate = vi.spyOn(client, 'invalidateQueries')
    threadChanged(client, PR, THREAD_FINDING_KEY)
    const keys = invalidate.mock.calls.map(([filters]) => filters?.queryKey)
    expect(keys).toContainEqual(eventsKey(THREAD_FINDING_KEY))
    expect(keys).toContainEqual(activityKey(PR))
  })
})
