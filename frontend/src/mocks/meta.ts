import { http, HttpResponse } from 'msw'
import type { components } from '../api/schema'

/**
 * `/api/meta` as the app serves it: it always sends the review settings (`MetaController`, UX-7), so the screens are
 * tested on what the app sends, never on less.
 */
export const MOCK_META: components['schemas']['Meta'] = {
  name: 'skeptic',
  version: '0.1.0-dev',
  features: {
    'example-feature': true,
  },
  reviewModels: ['opus', 'sonnet'],
  reviewEfforts: ['high', 'low', 'medium', 'xhigh', 'max'],
  reviewBudgetUsd: 15,
}

export const metaHandlers = [http.get('/api/meta', () => HttpResponse.json(MOCK_META))]
