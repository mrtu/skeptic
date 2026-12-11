import { http, HttpResponse } from 'msw'
import type { components } from '../api/schema'

/**
 * `/api/meta` as the app serves it: it always sends the review settings (`MetaController`, UX-7) and the
 * reply settings of THR §10, so the screens are tested on what the app sends, never on less.
 */
export const MOCK_META: components['schemas']['Meta'] = {
  name: 'skeptic',
  version: '0.1.0-dev',
  features: {
    'example-feature': true,
    impact: true,
  },
  reviewModels: ['opus', 'sonnet'],
  reviewEfforts: ['high', 'low', 'medium', 'xhigh', 'max'],
  reviewBudgetUsd: 15,
  // A finding's thread replies (THR §10): the contract's model, effort and budget a reply
  askModel: 'claude-opus-5-5',
  askEffort: 'medium',
  askBudgetUsd: 2,
}

export const metaHandlers = [http.get('/api/meta', () => HttpResponse.json(MOCK_META))]
