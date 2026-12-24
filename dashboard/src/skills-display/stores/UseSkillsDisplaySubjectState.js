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
import IconManagerService from '@/components/utils/iconPicker/IconManagerService.js'
import { useSkillsDisplayParentFrameState } from '@/skills-display/stores/UseSkillsDisplayParentFrameState.js'
import { useSkillsDisplayAttributesState } from '@/skills-display/stores/UseSkillsDisplayAttributesState.js'

export const useSkillsDisplaySubjectState = defineStore('skillDisplaySubjectState', () => {

    const skillsDisplayService = useSkillsDisplayService()
    const route = useRoute()
    const parentState = useSkillsDisplayParentFrameState()
    const displayAttributes = useSkillsDisplayAttributesState()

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
    const iconProjectId = isGlobalAndIndependentOfProject ? null : displayAttributes.projectId
    const serviceUrl = isGlobalAndIndependentOfProject ? undefined : displayAttributes.serviceUrl

    const dataLoader =  () => isGlobalAndIndependentOfProject ? GlobalBadgeService.getBadge(badgeId) : skillsDisplayService.getBadgeSkills(badgeId, isGlobal, includeSkills)
    return dataLoader()
      .then(async (badgeSummary) => {
        if (!isCurrent() || request !== subjectSummaryRequest) return null
        const displayBadge = isGlobal ? await IconManagerService.loadGlobalBadgeIcon(iconProjectId, badgeSummary, serviceUrl) : badgeSummary
        if (!isCurrent() || request !== subjectSummaryRequest) return null
        subjectSummary.value = displayBadge
        return displayBadge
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

    const applySkillReport = ({ skillId, projectId }, report) => {
      const { pointsEarned, totalPointsEarned, achievedOn, mostRecentlyPerformedOn, expirationDate, daysOfInactivityBeforeExp } = report
      const earnedPoints = pointsEarned > 0
      if (!earnedPoints && !mostRecentlyPerformedOn) return

      const isSourceSkill = report.skillId === skillId && report.projectId === projectId
      const update = (skill) => {
        if (!earnedPoints && !isSourceSkill && achievedOn != null &&
            (skill.achievedOn == null || new Date(skill.achievedOn).getTime() !== new Date(achievedOn).getTime())) {
          // A renewal can reach the client before the catalog copy has the current award.
          skill.mostRecentlyPerformedOn = null
          if (skill.isMotivationalSkill) skill.expirationDate = null
          return
        }
        if (earnedPoints) {
          // For daily expiration the report describes the current award cycle, including on a copy.
          const useReportedPoints = totalPointsEarned > 0 && (isSourceSkill || mostRecentlyPerformedOn != null)
          skill.points = useReportedPoints ? totalPointsEarned : skill.points + pointsEarned
          skill.todaysPoints += pointsEarned
          skill.meta.complete = skill.points >= skill.totalPoints
          skill.meta.inProgress = !skill.meta.complete
          skill.meta.withoutProgress = false
          skill.achievedOn = skill.meta.complete ? (achievedOn === undefined ? new Date() : achievedOn) : null
        } else if (isSourceSkill && achievedOn != null) {
          skill.achievedOn = achievedOn
        }
        if (mostRecentlyPerformedOn) {
          skill.mostRecentlyPerformedOn = mostRecentlyPerformedOn
          if (skill.isMotivationalSkill && daysOfInactivityBeforeExp != null) {
            Object.assign(skill, { expirationDate, daysOfInactivityBeforeExp })
          }
        }
      }
      if (skillSummary.value.skillId === skillId && skillSummary.value.projectId === projectId) {
        update(skillSummary.value)
      }
      const listedSkill = findSkillInSubjectSummary(skillId, projectId)
      if (!listedSkill) return

      const previousPoints = listedSkill.points
      const wasComplete = listedSkill.meta?.complete
      update(listedSkill)
      if (!earnedPoints) return

      subjectSummary.value.todaysPoints += pointsEarned
      subjectSummary.value.points += listedSkill.points - previousPoints

      // The server calculates progress toward the next level.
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
      } else if (subjectSummary.value.badgeId && listedSkill.meta.complete !== wasComplete) {
        subjectSummary.value.numSkillsAchieved += listedSkill.meta.complete ? 1 : -1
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
      applySkillReport,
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
