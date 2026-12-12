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
import { threadsHandlers } from './threads'
import { activityHandlers } from './activity'
import { flowHandlers } from './flow'
import { planHandlers } from './plan'
import { annotationHandlers } from './annotations'
import { explainHandlers } from './explain'

// The workspace mock PR answers first and falls through to the shared mocks for every other PR. The code
// mocks answer for their own commits only, after the diff mocks have answered for the workspace PR's head. The flow
// mocks answer for their own commits and PR only, so they go first. The plan mocks answer every PR's units, and the
// graph at the workspace head for the plan's symbols, so they go before the code mocks. The annotation mocks answer
// their own routes only (the workspace PR's and the analysing PR's annotations, symbols at the workspace head). The
// explanation mocks answer `/explain` only, for every PR
export const handlers = [
  ...annotationHandlers,
  ...explainHandlers,
  ...flowHandlers,
  ...planHandlers,
  ...diffHandlers,
  ...codeHandlers,
  ...treeHandlers,
  ...draftsHandlers,
  ...rereviewHandlers,
  ...threadsHandlers,
  ...activityHandlers,
  ...sessionHandlers,
  ...metaHandlers,
  ...prsHandlers,
  ...findingsHandlers,
  ...jobsHandlers,
]
