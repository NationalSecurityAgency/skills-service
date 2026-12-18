/*
 * Copyright 2024 SkillTree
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
import { ref } from 'vue'
import { defineStore } from 'pinia'
import { useSkillsDisplayService } from '@/skills-display/services/UseSkillsDisplayService.js'
import { useRoute } from 'vue-router'
import GlobalBadgeService from '@/components/badges/global/GlobalBadgeService.js'
import { useSkillsDisplayParentFrameState } from '@/skills-display/stores/UseSkillsDisplayParentFrameState.js'

export const useSkillsDisplaySubjectState = defineStore('skillDisplaySubjectState', () => {

    const skillsDisplayService = useSkillsDisplayService()
    const route = useRoute()
    const parentState = useSkillsDisplayParentFrameState()

    const loadingSubjectSummary = ref(true)
    const loadingBadgeSummary = ref(true)
    const loadingSkillsGroupSummary = ref(true)
    const loadingSkillTagSummary = ref(true)
    const subjectSummary = ref({})
    const loadingSkillSummary = ref(true)
    const skillSummary = ref({})
    let subjectSummaryRequest = 0
    let skillSummaryRequest = 0
    // Explicit iframe recovery reset, not a watcher for switching preview learners.
    const reset = () => {
      subjectSummaryRequest += 1
      skillSummaryRequest += 1
      subjectSummary.value = {}
      skillSummary.value = {}
      loadingSubjectSummary.value = true
      loadingBadgeSummary.value = true
      loadingSkillsGroupSummary.value = true
      loadingSkillTagSummary.value = true
      loadingSkillSummary.value = true
    }

    const loadSubjectSummary = (subjectId, includeSkills = true) => {
      const isCurrent = parentState.captureAuthGeneration()
      const request = ++subjectSummaryRequest
      loadingSubjectSummary.value = true
      return skillsDisplayService.loadSubjectSummary(subjectId, includeSkills)
        .then((res) => {
          if (!isCurrent() || request !== subjectSummaryRequest) return null
          res.skills?.forEach(skill => skill.subjectId = subjectId)
          subjectSummary.value = res
          return res
        }).finally(() => {
          if (isCurrent() && request === subjectSummaryRequest) loadingSubjectSummary.value = false
        })
    }
  const loadBadgeSummary = (badgeId, isGlobal = false, includeSkills = true, { background = false } = {}) => {
    const isCurrent = parentState.captureAuthGeneration()
    const request = ++subjectSummaryRequest
    if (!background) loadingBadgeSummary.value = true
    const isGlobalAndIndependentOfProject = isGlobal && route.name === 'globalBadgeDetails'

    const dataLoader =  () => isGlobalAndIndependentOfProject ? GlobalBadgeService.getBadge(badgeId) : skillsDisplayService.getBadgeSkills(badgeId, isGlobal, includeSkills)
    return dataLoader()
      .then((badgeSummary) => {
        if (!isCurrent() || request !== subjectSummaryRequest) return null
        subjectSummary.value = badgeSummary
        return badgeSummary
      }).finally(() => {
        if (isCurrent() && request === subjectSummaryRequest) loadingBadgeSummary.value = false
      })
  }

    const loadSkillSummary = (skillId, optionalCrossProjectId, subjectId) => {
      const isCurrent = parentState.captureAuthGeneration()
      const request = ++skillSummaryRequest
      loadingSkillSummary.value = true
      return skillsDisplayService.getSkillSummary(skillId, optionalCrossProjectId, subjectId)
        .then((res) => {
          if (!isCurrent() || request !== skillSummaryRequest) return null
          skillSummary.value = res
          return res
        }).finally(() => {
          if (isCurrent() && request === skillSummaryRequest) loadingSkillSummary.value = false
        })
    }

    const loadSkillsGroupSummary = (groupId) => {
      const isCurrent = parentState.captureAuthGeneration()
      const request = ++subjectSummaryRequest
      loadingSkillsGroupSummary.value = true
      return skillsDisplayService.getSkillsGroupSummary(groupId)
          .then((res) => {
            if (!isCurrent() || request !== subjectSummaryRequest) return null
            subjectSummary.value = res
            return res
          }).finally(() => {
            if (isCurrent() && request === subjectSummaryRequest) loadingSkillsGroupSummary.value = false
          })
    }

    const loadSkillTagSummary = (tagId) => {
      const isCurrent = parentState.captureAuthGeneration()
      const request = ++subjectSummaryRequest
      loadingSkillTagSummary.value = true
      return skillsDisplayService.getSkillTagSummary(tagId)
        .then((res) => {
          if (!isCurrent() || request !== subjectSummaryRequest) return null
          subjectSummary.value = res
          return res
        }).finally(() => {
          if (isCurrent() && request === subjectSummaryRequest) loadingSkillTagSummary.value = false
        })
    }

    const updateSingleSkillPoints = (skill, pts, achievedOn) => {
      skill.points = skill.points + pts
      skill.todaysPoints = skill.todaysPoints + pts
      if (skill.points === skill.totalPoints) {
        skill.meta.complete = true
        skill.achievedOn = achievedOn ?? new Date()
      }
    }

    const addPoints = ({ skillId, projectId }, pts, achievedOn) => {
      if (pts > 0) {
        if (skillSummary.value.skillId === skillId && skillSummary.value.projectId === projectId) {
          updateSingleSkillPoints(skillSummary.value, pts, achievedOn)
        }
        if (subjectSummary.value?.skills) {
          const foundSkill = findSkillInSubjectSummary(skillId, projectId)
          if (foundSkill) {
            updateSingleSkillPoints(foundSkill, pts, achievedOn)

            subjectSummary.value.todaysPoints += pts
            subjectSummary.value.points += pts

            // calculating next level is outside the UIs scope, need to delegate
            if (subjectSummary.value.subjectId) {
              skillsDisplayService.loadSubjectSummary(subjectSummary.value.subjectId, false)
                .then((res) => {
                  subjectSummary.value.skillsLevel = res.skillsLevel
                  subjectSummary.value.lastLevelAchieved = res.lastLevelAchieved
                  subjectSummary.value.levelPoints = res.levelPoints
                  subjectSummary.value.levelTotalPoints = res.levelTotalPoints
                  subjectSummary.value.totalLevels = res.totalLevels
                  subjectSummary.value.skillsAchieved = res.skillsAchieved
                })
            } else if (subjectSummary.value.badgeId) {
              if (foundSkill.meta.complete) {
                subjectSummary.value.numSkillsAchieved += 1
              }
            }
          }
        }
      }
    }
    const updateSkillPerformance = ({ skillId, projectId }, report) => {
      const { achievedOn, mostRecentlyPerformedOn, expirationDate, daysOfInactivityBeforeExp } = report
      const renewal = report.pointsEarned === 0 && achievedOn != null
      const isSourceSkill = report.skillId === skillId && report.projectId === projectId
      const update = (skill) => {
        if (renewal && !isSourceSkill &&
            (skill.achievedOn == null || new Date(skill.achievedOn).getTime() !== new Date(achievedOn).getTime())) {
          // The copy's award can lag behind the source after expiration and re-earning.
          skill.mostRecentlyPerformedOn = null
          if (skill.isMotivationalSkill) skill.expirationDate = null
          return
        }
        if (renewal && isSourceSkill) skill.achievedOn = achievedOn
        skill.mostRecentlyPerformedOn = mostRecentlyPerformedOn
        if (skill.isMotivationalSkill && daysOfInactivityBeforeExp != null) {
          Object.assign(skill, { expirationDate, daysOfInactivityBeforeExp })
        }
      }
      if (skillSummary.value.skillId === skillId && skillSummary.value.projectId === projectId) {
        update(skillSummary.value)
      }
      const listedSkill = findSkillInSubjectSummary(skillId, projectId)
      if (listedSkill) {
        update(listedSkill)
      }
    }
    const nullifyExpirationDate = (skillId) => {
      let found = false
      if (skillSummary.value?.skillId === skillId) {
        skillSummary.value.expirationDate = null
        found = true
        return
      }
      if (subjectSummary.value?.skills) {
        const foundSkill = subjectSummary.value.skills.find((item) => item.skillId === skillId)
        if (foundSkill) {
          foundSkill.expirationDate = null
          found = true
          return
        }
      }
      if (!found) {
        console.warn(`could not find skill ${skillId}`)
      }
    }

    const findSkillInSubjectSummary = (skillId, projectId) => {
      const matches = (skill) => skill.skillId === skillId && (projectId == null || skill.projectId === projectId)
      for (const skill of subjectSummary.value.skills || []) {
        if (matches(skill)) return skill
        const child = skill.isSkillsGroupType && skill.children?.find(matches)
        if (child) return child
      }
      return null
    }

  const updateDescription = (desc) => {
    const foundSkill = findSkillInSubjectSummary(desc.skillId)
    if (foundSkill) {
      foundSkill.description = desc;
      foundSkill.videoSummary = desc.videoSummary;
    }
  }

    return {
      reset,
      loadSubjectSummary,
      loadingSubjectSummary,
      subjectSummary,
      loadSkillSummary,
      skillSummary,
      loadingSkillSummary,
      addPoints,
      updateSkillPerformance,
      nullifyExpirationDate,
      updateDescription,
      loadingBadgeSummary,
      loadBadgeSummary,
      loadSkillsGroupSummary,
      loadingSkillsGroupSummary,
      loadSkillTagSummary,
      loadingSkillTagSummary,
    }

  }
)
