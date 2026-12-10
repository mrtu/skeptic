import { describe, expect, it } from 'vitest'
import { validateRereviewSearch } from './search'

describe("the PR page's search", () => {
  it('takes the Since review tab beside the workspace’s own, and drops anything else', () => {
    expect(validateRereviewSearch({ tab: 'since' })).toEqual({ tab: 'since' })
    expect(validateRereviewSearch({ tab: 'agent', finding: '18301-W1' })).toEqual({
      tab: 'agent',
      finding: '18301-W1',
    })
    expect(validateRereviewSearch({ tab: 'javascript:alert(1)' })).toEqual({})
    expect(validateRereviewSearch({ file: '../etc/passwd', tab: 'since' })).toEqual({
      tab: 'since',
    })
  })
})
