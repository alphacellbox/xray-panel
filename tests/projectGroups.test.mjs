import assert from 'node:assert/strict'
import test from 'node:test'
import { projectGroups } from '../frontend/src/projectGroups.js'

const projects = [{ id: 3, name: 'QA' }, { id: 1, name: 'Reco' }, { id: 2, name: 'Triage' }]
const folders = [
  { id: 2, name: 'Empty', projectIds: [] },
  { id: 3, name: 'Hidden', projectIds: [8] },
  { id: 1, name: 'Website', projectIds: [1, 3, 7] },
]

test('a board without folders keeps the original flat picker and move menu', () => {
  for (const data of [undefined, []]) {
    assert.deepEqual(projectGroups(projects, data), [{ id: null, label: '', projects }])
  }
  assert.deepEqual(projectGroups([], folders), [])
})

test('groups retain board order, skip hidden projects and keep ungrouped destinations', () => {
  assert.deepEqual(projectGroups(projects, folders), [
    { id: 1, label: 'Folder: Website', projects: projects.slice(0, 2) },
    { id: null, label: 'Ungrouped', projects: [projects[2]] },
  ])
  assert.deepEqual(projectGroups([projects[2]], folders), [
    { id: null, label: 'Ungrouped', projects: [projects[2]] },
  ])
})

test('a folder named Ungrouped has its own group, even when names look like built-in labels', () => {
  const first = { id: 4, name: 'Ungrouped', projectIds: [2] }
  const groups = projectGroups(projects, [first, ...folders])
  assert.deepEqual(groups.map(g => g.label), ['Folder: Ungrouped', 'Folder: Website'])
  assert.deepEqual(groups.flatMap(g => g.projects.map(p => p.id)), [2, 3, 1])
  assert.deepEqual(folders[2].projectIds, [1, 3, 7])
})
