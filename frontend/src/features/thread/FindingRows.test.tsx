// The Findings tab's rows (UX-13): the shared findings list with the thread mark in its row slot, not a copy of it,
// and a finding opened from its row with the reply settings the app's /api/meta sends
import { fireEvent, screen, within } from '@testing-library/react'
import { useState } from 'react'
import { describe, expect, it, vi } from 'vitest'
import { THREAD_FINDING_KEY } from '../../mocks/findings'
import { metaHandlers } from '../../mocks/meta'
import { FindingDetail } from './FindingDetail'
import { FindingRows } from './FindingRows'
import { renderWithClient, useThreadServer, WithFindings } from './test-utils'

const list = vi.hoisted(() => ({ renders: 0 }))

vi.mock('../findings', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../findings')>()
  return {
    ...actual,
    FindingsList: (props: Parameters<typeof actual.FindingsList>[0]) => {
      list.renders++
      return actual.FindingsList(props)
    },
  }
})

const PR = 18287
const { server } = useThreadServer()

function Rows() {
  const [selected, setSelected] = useState<string>()
  const [opened, setOpened] = useState<string>()
  return (
    <WithFindings pr={PR}>
      {(findings) => {
        const open = findings.find((f) => f.key === opened)
        return open ? (
          <FindingDetail pr={PR} finding={open} onBack={() => setOpened(undefined)} pollMs={10} />
        ) : (
          <FindingRows
            findings={findings}
            selectedKey={selected}
            onSelectFinding={setSelected}
            onOpenFinding={setOpened}
          />
        )
      }}
    </WithFindings>
  )
}

const row = (key: string) =>
  document.querySelector<HTMLElement>(`.finding-row[data-finding-key="${key}"]`)!

describe('FindingRows', () => {
  it('is the shared findings list, with the thread mark in its row slot', async () => {
    list.renders = 0
    renderWithClient(<Rows />)
    await screen.findByText('Missing org scope on save')
    expect(list.renders).toBeGreaterThan(0)
    const mark = within(row(THREAD_FINDING_KEY)).getByRole('button', { name: /^Open the thread/ })
    // The slot sits between the row's button and its authorship mark
    expect(mark.previousElementSibling).toHaveClass('finding-row-button')
  })

  it('opens a finding from its mark with the reply budget the app sends in /api/meta', async () => {
    // The app's own /api/meta mock, not the thread tests' richer one
    server.use(...metaHandlers)
    renderWithClient(<Rows />)
    await screen.findByText('Missing org scope on save')
    fireEvent.click(
      within(row(THREAD_FINDING_KEY)).getByRole('button', { name: /^Open the thread/ }),
    )
    expect(await screen.findByText(/medium effort · up to \$2\.00 a reply/)).toBeTruthy()
  })
})
