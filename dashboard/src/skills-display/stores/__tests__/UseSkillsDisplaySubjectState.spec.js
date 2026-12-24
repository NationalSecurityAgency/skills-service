/*
 * Copyright 2026 SkillTree
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useSkillsDisplaySubjectState } from '../UseSkillsDisplaySubjectState.js'

const { service, auth } = vi.hoisted(() => ({
  service: {
    getSkillSummary: vi.fn(),
    getBadgeSkills: vi.fn(),
    loadSubjectSummary: vi.fn(),
    getSkillsGroupSummary: vi.fn(),
    getSkillTagSummary: vi.fn(),
  },
  auth: { generation: 0 },
}))
vi.mock('@/skills-display/services/UseSkillsDisplayService.js', () => ({ useSkillsDisplayService: () => service }))
vi.mock('vue-router', () => ({
  useRoute: () => ({ name: 'badgeDetailsLocalTest' }),
  useRouter: () => ({}),
}))
vi.mock('@/components/badges/global/GlobalBadgeService.js', () => ({ default: { getBadge: vi.fn() } }))
vi.mock('@/skills-display/stores/UseSkillsDisplayParentFrameState.js', () => ({
  useSkillsDisplayParentFrameState: () => ({
    captureAuthGeneration: () => {
      const generation = auth.generation
      return () => generation === auth.generation
    },
  }),
}))

const deferred = () => {
  let resolve
  const promise = new Promise((done) => { resolve = done })
  return { promise, resolve }
}

describe('skills display summaries', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.resetAllMocks()
    auth.generation = 0
  })

  it('keeps the newer skill summary when an older request finishes last', async () => {
    const older = deferred()
    const newer = deferred()
    service.getSkillSummary.mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise)
    const store = useSkillsDisplaySubjectState()
    const first = store.loadSkillSummary('skill1')
    const second = store.loadSkillSummary('skill2')
    newer.resolve({ skillId: 'skill2' })
    await second
    older.resolve({ skillId: 'skill1' })
    expect(await first).toBeNull()
    expect(store.skillSummary.skillId).toBe('skill2')
    expect(store.loadingSkillSummary).toBe(false)
  })

  it('does not let an older skill request clear the newer request loading indicator', async () => {
    const older = deferred()
    const newer = deferred()
    service.getSkillSummary.mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise)
    const store = useSkillsDisplaySubjectState()
    const first = store.loadSkillSummary('skill1')
    const second = store.loadSkillSummary('skill2')
    older.resolve({ skillId: 'skill1' })
    await first
    expect(store.loadingSkillSummary).toBe(true)
    newer.resolve({ skillId: 'skill2' })
    await second
    expect(store.loadingSkillSummary).toBe(false)
  })

  it('keeps the newer badge summary when an older request finishes last', async () => {
    const older = deferred()
    const newer = deferred()
    service.getBadgeSkills.mockReturnValueOnce(older.promise).mockReturnValueOnce(newer.promise)
    const store = useSkillsDisplaySubjectState()
    const first = store.loadBadgeSummary('badge1')
    const second = store.loadBadgeSummary('badge2')
    newer.resolve({ badgeId: 'badge2', badgeAchieved: true })
    await second
    older.resolve({ badgeId: 'badge1', badgeAchieved: false })
    expect(await first).toBeNull()
    expect(store.subjectSummary.badgeId).toBe('badge2')
  })

  it('does not replace a new subject with an old badge summary', async () => {
    const older = deferred()
    service.getBadgeSkills.mockReturnValueOnce(older.promise)
    service.loadSubjectSummary.mockResolvedValueOnce({ subjectId: 'subject2', skills: [] })
    const store = useSkillsDisplaySubjectState()
    const first = store.loadBadgeSummary('badge1')
    await store.loadSubjectSummary('subject2')
    older.resolve({ badgeId: 'badge1' })
    expect(await first).toBeNull()
    expect(store.subjectSummary.subjectId).toBe('subject2')
  })

  it('refreshes badge achievement in the background without hiding the page', async () => {
    const refresh = deferred()
    service.getBadgeSkills.mockResolvedValueOnce({ badgeId: 'badge1', badgeAchieved: false }).mockReturnValueOnce(refresh.promise)
    const store = useSkillsDisplaySubjectState()
    await store.loadBadgeSummary('badge1')
    const pending = store.loadBadgeSummary('badge1', false, true, { background: true })
    expect(store.loadingBadgeSummary).toBe(false)
    refresh.resolve({ badgeId: 'badge1', badgeAchieved: true })
    await pending
    expect(store.subjectSummary.badgeAchieved).toBe(true)
  })

  it('ignores summaries from a retired authentication generation', async () => {
    const pending = deferred()
    service.getSkillSummary.mockReturnValueOnce(pending.promise)
    const store = useSkillsDisplaySubjectState()
    const request = store.loadSkillSummary('skill1')
    auth.generation += 1
    store.reset()
    pending.resolve({ skillId: 'skill1' })
    expect(await request).toBeNull()
    expect(store.skillSummary).toEqual({})
    expect(store.loadingSkillSummary).toBe(true)
  })

  it.each([
    { name: 'a stale source skill', projectId: 'source', awardIsCurrent: false, showLatestCredit: true },
    { name: 'a synced catalog copy', projectId: 'catalog', awardIsCurrent: true, showLatestCredit: true },
    { name: 'a stale catalog copy', projectId: 'catalog', awardIsCurrent: false, showLatestCredit: false },
  ])('applies renewal dates to $name', async ({ projectId, awardIsCurrent, showLatestCredit }) => {
    const expiredAward = '2026-11-01T12:00:00Z'
    const currentAward = '2026-12-02T12:00:00Z'
    const renewalDate = '2026-12-03T12:00:00Z'
    const expirationDate = projectId === 'source' ? null : '2027-01-02T01:00:00Z'
    const cachedAward = awardIsCurrent ? currentAward : expiredAward
    const skill = {
      skillId: 'skill1', projectId, isMotivationalSkill: true, achievedOn: cachedAward,
      mostRecentlyPerformedOn: cachedAward, expirationDate: '2027-01-01T12:00:00Z',
    }
    service.getSkillSummary.mockResolvedValueOnce({ ...skill })
    service.loadSubjectSummary.mockResolvedValueOnce({ subjectId: 'subject1', skills: [{ ...skill }] })
    const store = useSkillsDisplaySubjectState()
    await store.loadSubjectSummary('subject1')
    await store.loadSkillSummary('skill1')

    store.applySkillReport(skill, {
      skillId: 'skill1', projectId: 'source', pointsEarned: 0, achievedOn: currentAward,
      mostRecentlyPerformedOn: renewalDate, expirationDate, daysOfInactivityBeforeExp: 30,
    })

    for (const summary of [store.skillSummary, store.subjectSummary.skills[0]]) {
      expect(summary.achievedOn).toBe(showLatestCredit ? currentAward : expiredAward)
      expect(summary.mostRecentlyPerformedOn).toBe(showLatestCredit ? renewalDate : null)
      expect(summary.expirationDate).toBe(showLatestCredit ? expirationDate : null)
    }
  })

  it('replaces expired catalog progress with the current points and dates from a report', async () => {
    const expiredAward = '2026-11-01T12:00:00Z'
    const latestCredit = '2026-12-03T12:00:00Z'
    const skill = {
      skillId: 'skill1', projectId: 'catalog', isMotivationalSkill: true,
      points: 200, totalPoints: 200, todaysPoints: 0, meta: { complete: true },
      achievedOn: expiredAward, mostRecentlyPerformedOn: expiredAward,
    }
    service.getSkillSummary.mockResolvedValueOnce({ ...skill, meta: { ...skill.meta } })
    service.getBadgeSkills.mockResolvedValueOnce({
      badgeId: 'badge1', points: 200, todaysPoints: 0, numSkillsAchieved: 1, skills: [skill],
    })
    const store = useSkillsDisplaySubjectState()
    await store.loadBadgeSummary('badge1')
    await store.loadSkillSummary('skill1')

    store.applySkillReport(skill, {
      skillId: 'skill1', projectId: 'source', pointsEarned: 100, totalPointsEarned: 100,
      achievedOn: null, mostRecentlyPerformedOn: latestCredit,
    })

    for (const summary of [store.skillSummary, store.subjectSummary.skills[0]]) {
      expect(summary.points).toBe(100)
      expect(summary.meta).toMatchObject({ complete: false, inProgress: true })
      expect(summary.achievedOn).toBeNull()
      expect(summary.mostRecentlyPerformedOn).toBe(latestCredit)
    }
    expect(store.subjectSummary.points).toBe(100)
    expect(store.subjectSummary.numSkillsAchieved).toBe(0)
  })
})
