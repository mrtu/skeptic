import type { components } from '../../api/schema'

type Schemas = components['schemas']

export type ChangedFile = Schemas['ChangedFile']
export type FileDiff = Schemas['FileDiff']
export type Hunk = Schemas['Hunk']
export type DiffLine = Schemas['DiffLine']
export type Finding = Schemas['Finding']
export type Anchor = Schemas['Anchor']
export type Hint = Schemas['Hint']
export type ReviewThread = Schemas['ReviewThread']
export type Side = Schemas['Side']
export type Severity = Schemas['Severity']
export type SourceFile = Schemas['SourceFile']

export type DiffMode = 'unified' | 'split'
