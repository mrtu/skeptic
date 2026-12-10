import { sessionHandlers } from './session'
import { metaHandlers } from './meta'
import { prsHandlers } from './prs'
import { findingsHandlers } from './findings'
import { jobsHandlers } from './jobs'
import { diffHandlers } from './diff'
import { codeHandlers } from './code'
import { treeHandlers } from './tree'
import { draftsHandlers } from './drafts'
import { rereviewHandlers } from './rereview'

// The workspace mock PR answers first and falls through to the shared mocks for every other PR. The code
// mocks answer for their own commits only, after the diff mocks have answered for the workspace PR's head
export const handlers = [
  ...diffHandlers,
  ...codeHandlers,
  ...treeHandlers,
  ...draftsHandlers,
  ...rereviewHandlers,
  ...sessionHandlers,
  ...metaHandlers,
  ...prsHandlers,
  ...findingsHandlers,
  ...jobsHandlers,
]
