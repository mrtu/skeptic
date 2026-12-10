import { useQueryClient } from '@tanstack/react-query'
import { useEffect, useMemo, useState } from 'react'
import type { JobEvent } from './api'
import { mergeEvents } from './trace'

/**
 * A job's events: its `recentEvents` and, while it is queued or running, the ones `/api/jobs/{id}/events` streams
 * (UX §4). One stream per page, for the job shown. The browser's `EventSource` reconnects by itself and sends
 * `Last-Event-ID`, so an error never closes it, and events that arrive twice (a reconnect, a refetch of the job)
 * are kept once per sequence number.
 */
export function useJobEvents(
  id: string,
  recent: readonly JobEvent[] | undefined,
  active: boolean,
): JobEvent[] {
  const client = useQueryClient()
  const [live, setLive] = useState<{ id: string; events: JobEvent[] }>({ id, events: [] })

  useEffect(() => {
    if (!active || typeof EventSource === 'undefined') return
    const source = new EventSource(`/api/jobs/${encodeURIComponent(id)}/events`)
    source.addEventListener('job-event', (message) => {
      let event: JobEvent
      try {
        event = JSON.parse((message as MessageEvent<string>).data) as JobEvent
      } catch {
        return
      }
      if (typeof event?.sequence !== 'number') return
      setLive((prev) => ({
        id,
        events: prev.id === id ? [...prev.events, event] : [event],
      }))
    })
    const refresh = () => {
      void client.invalidateQueries({ queryKey: ['jobs', id] })
      void client.invalidateQueries({ queryKey: ['jobs', 'list'] })
    }
    source.addEventListener('job', refresh)
    source.addEventListener('end', () => {
      refresh()
      source.close()
    })
    source.onerror = () => {
      // The browser reconnects with Last-Event-ID: nothing to do
    }
    return () => source.close()
  }, [id, active, client])

  const own = live.id === id ? live.events : []
  return useMemo(() => mergeEvents(recent, own), [recent, own])
}
