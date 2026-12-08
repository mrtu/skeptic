import { sessionHandlers } from './session'
import { metaHandlers } from './meta'
import { prsHandlers } from './prs'
import { findingsHandlers } from './findings'
import { jobsHandlers } from './jobs'
import { diffHandlers } from './diff'

// The workspace mock PR answers first and falls through to the shared mocks for every other PR
export const handlers = [
  ...diffHandlers,
  ...sessionHandlers,
  ...metaHandlers,
  ...prsHandlers,
  ...findingsHandlers,
  ...jobsHandlers,
]
