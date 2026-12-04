import { sessionHandlers } from './session'
import { metaHandlers } from './meta'
import { prsHandlers } from './prs'
import { findingsHandlers } from './findings'
import { jobsHandlers } from './jobs'

export const handlers = [
  ...sessionHandlers,
  ...metaHandlers,
  ...prsHandlers,
  ...findingsHandlers,
  ...jobsHandlers,
]
