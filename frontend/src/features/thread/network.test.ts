// A Send while the browser says it is offline (wave THR review, T6-5): the API is on loopback, so the mutation runs
// at once, or fails at once, and is never held to replay a paid reply minutes later
import { MutationObserver, onlineManager } from '@tanstack/react-query'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createQueryClient } from '../../ui/bootstrap'

afterEach(() => onlineManager.setOnline(true))

describe("the app's query client", () => {
  it('runs a mutation while the browser is offline, never holding it for the reconnect', async () => {
    const client = createQueryClient()
    onlineManager.setOnline(false)
    const post = vi.fn(() => Promise.resolve('posted'))
    const observer = new MutationObserver(client, { mutationFn: post })
    await expect(observer.mutate()).resolves.toBe('posted')
    expect(post).toHaveBeenCalledTimes(1)
    expect(observer.getCurrentResult().isPaused).toBe(false)
  })
})
