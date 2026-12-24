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
import axios from 'axios'
import {useSkillsDisplayAttributesState} from '@/skills-display/stores/UseSkillsDisplayAttributesState.js'
import {useRoute} from 'vue-router'
import {useAppConfig} from '@/common-components/stores/UseAppConfig.js'
import SkillType from "@/common-components/utilities/SkillType.js";

export const useSkillsDisplayService = () => {
  const servicePath = '/api/projects'
  const attributes = useSkillsDisplayAttributesState()
  const route = useRoute()
  const appConfig = useAppConfig()

  const getUserIdAndVersionParams = () => {
    let config = {}
    if (attributes.userId) {
      config.userId = attributes.userId
    }
    if (appConfig.isPkiAuthenticated) {
      config.idType = 'ID'
    }
    if (attributes.version != null && attributes.version !== '') {
      config.version = attributes.version
    }
    return config
  }

  const loadUserProjectSummary = () => {
    return axios.get(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/summary`, {
      params: getUserIdAndVersionParams()
    }).then((result) => {
      return result.data
    })
  }

  const initializeUserProgress = () => {
    return axios.post(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/progress/initialize`, {})
      .then((result) => result.data)
  }

  const loadUserSkillsRanking = (subjectId) => {
    let url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/subjects/${encodeURIComponent(subjectId)}/rank`
    if (!subjectId) {
      url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/rank`
    }
    return axios.get(url, {
      params: getUserIdAndVersionParams()
    }).then((result) => {
      return result.data
    })
  }

  const loadSubjectSummary = (subjectId, includeSkills = true) => {
    const params = getUserIdAndVersionParams()
    params.includeSkills = includeSkills
    return axios.get(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/subjects/${encodeURIComponent(subjectId)}/summary`, {
      params
    }).then((result) => {
      return addMetaToSummary(result.data)
    })
  }

  const addMetaToSummary = (summary) => {
    const res = summary
    res.skills = res.skills?.map((item) => {
      const skillRes = addMeta(item)
      const isSkillsGroupType = item.type === 'SkillsGroup'
      if (isSkillsGroupType) {

        if (item.children) {
          skillRes.children = skillRes.children.map((child) => addMeta(child, item.skillId))
          const numSkillsRequired = skillRes.numSkillsRequired === -1 ? skillRes.children.length : skillRes.numSkillsRequired
          const numSkillsCompleted = skillRes.children.filter((childSkill) => childSkill.meta.complete).length
          skillRes.meta.complete = numSkillsCompleted >= numSkillsRequired
        }
      }

      return skillRes
    })
    return res
  }

  const addMeta = (skill, groupId = null) => {
    const isSkillsGroupType = skill.type === 'SkillsGroup'
    const copy = {
      ...skill,
      isSkillsGroupType,
      isSkillType: !isSkillsGroupType,
      groupId
    }
    copy.meta = {
      complete: skill.points != null && skill.points >= skill.totalPoints,
      withoutProgress: skill.points === 0,
      inProgress: skill.points > 0 && skill.points < skill.totalPoints,
      pendingApproval: skill.selfReporting && skill.selfReporting.requestedOn && !skill.selfReporting.rejectedOn,
      belongsToBadge: skill.badges && skill.badges.length > 0,
      hasTag: skill.tags && skill.tags.length > 0,
      approval: skill.selfReporting && skill.selfReporting.type === 'Approval',
      honorSystem: skill.selfReporting && skill.selfReporting.type === 'HonorSystem',
      quiz: skill.selfReporting && skill.selfReporting.type === 'Quiz',
      survey: skill.selfReporting && skill.selfReporting.type === 'Survey',
      video: skill.selfReporting && skill.selfReporting.type === 'Video',
      subjectId: route.params.subjectId
    }
    return copy
  }


  const updateSkillHistory = (projectId, skillId) => {
    if (appConfig.dbUpgradeInProgress) {
      return Promise.resolve({})
    }

    return axios.post(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(projectId)}/skills/visited/${encodeURIComponent(skillId)}`).then((res) => res.data)
  }

  const getSkillSummary = (skillId, optionalCrossProjectId, subjectId) => {
    let url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/`
    if (optionalCrossProjectId) {
      url += `projects/${encodeURIComponent(optionalCrossProjectId)}/`
    }

    if (subjectId) {
      url += `subjects/${subjectId}/`
    }
    url += `skills/${encodeURIComponent(skillId)}/summary`

    return axios.get(url, {
      params: getUserIdAndVersionParams(),
      withCredentials: true
    }).then((result) => addMeta(result.data))
  }

  const getSkillsGroupSummary = (groupId) => {
    let url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/groups/${encodeURIComponent(groupId)}/summary`
    return axios.get(url, {
      params: getUserIdAndVersionParams(),
      withCredentials: true
    }).then((result) => addMetaToSummary(result.data))
  }

  const getSkillTagSummary = (tagId) => {
    const url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/tags/${encodeURIComponent(tagId)}/summary`
    return axios.get(url, {
      params: getUserIdAndVersionParams(),
      withCredentials: true
    }).then((result) => addMetaToSummary(result.data))
  }

  const getAllProjectSkillTagSummaries = () => {
    const url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/tags/summary`
    return axios.get(url, {
      params: getUserIdAndVersionParams(),
      withCredentials: true
    }).then((result) => addMetaToSummary(result.data))
  }

  const getProjectNavigableItems = () => {
    return axios.get(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/navigableItems`, {
      params: ({ ...getUserIdAndVersionParams() })
    }).then((result) => result.data)
  }
  const getDescriptionForSkill = (skillId) => {
    let url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/skills/${encodeURIComponent(skillId)}/description`
    const response = axios.get(url, {
      params: {
        ...getUserIdAndVersionParams(),
      }
    }).then((result) => result.data)
    return response
  }

  const getDescriptions = (parentId, type = 'subject') => {
    let url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/subjects/${encodeURIComponent(parentId)}/descriptions`
    if (SkillType.isSkillsGroup(type)) {
      url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/groups/${encodeURIComponent(parentId)}/descriptions`
    }
    if (type === 'badge' || type === 'global-badge') {
      url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/badges/${encodeURIComponent(parentId)}/descriptions`
    }
    if (type === 'tag') {
      url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/tags/${encodeURIComponent(parentId)}/descriptions`
    }
    return axios.get(url, {
      params: {
        ...getUserIdAndVersionParams(),
        global: type === 'global-badge'
      }
    }).then((result) => result.data)
  }

  const skillReportingUrl = ({ skillId, projectId, crossProject }) => {
    const projectUrl = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}`
    const skillProjectUrl = crossProject ? `${projectUrl}/crossProject/${encodeURIComponent(projectId)}` : projectUrl
    return `${skillProjectUrl}/skills/${encodeURIComponent(skillId)}`
  }

  const validateApprovalJustification = (skill, value) => {
    return axios.post(`${skillReportingUrl(skill)}/validation/description`, { value }).then(({ data }) => data)
  }

  const addPrefixToApprovalJustification = (skill, value, prefix) => {
    return axios.post(`${skillReportingUrl(skill)}/validation/addPrefixToInvalidParagraphs`, { value, prefix }).then(({ data }) => data)
  }

  const reportSkill = (skill, approvalRequestedMsg, requestConfig = {}) => {
    const { skillId, projectId, pointIncrement } = skill
    return axios.post(skillReportingUrl(skill), {
      ...getUserIdAndVersionParams(),
      approvalRequestedMsg
    }, { handleErrorCode: 400, ...requestConfig }).then(({ data }) => {
      const isCopy = data.projectId !== projectId || data.skillId !== skillId
      if (isCopy && data.mostRecentlyPerformedOn && data.pointsEarned > 0 && pointIncrement > 0) {
        // The source reports occurrences in its own point increment; the copy can have a different one.
        return {
          ...data,
          pointsEarned: pointIncrement,
          totalPointsEarned: (data.totalPointsEarned / data.pointsEarned) * pointIncrement,
          totalPoints: (data.totalPoints / data.pointsEarned) * pointIncrement,
        }
      }
      return data
    })
  }

  const removeApprovalRejection = (rejectionId) => {
    return axios.delete(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/rejections/${encodeURIComponent(rejectionId)}`, {
      params: getUserIdAndVersionParams()
    }).then((result) => result.data)
  }

  const getBadgeSummaries = () => {
    return axios.get(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/badges/summary`, {
      params: getUserIdAndVersionParams()
    }).then((result) => result.data.map((summary) => addMetaToSummary(summary)))
  }

  const getBadgeSkills = (badgeId, global = null, includeSkills = true) => {
    const requestParams = getUserIdAndVersionParams()
    requestParams.global = global
    requestParams.includeSkills = includeSkills
    return axios.get(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/badges/${encodeURIComponent(badgeId)}/summary`, {
      params: requestParams
    }).then((result) => {
      if (includeSkills) {
        const res = addMetaToSummary(result.data)
        if (res.projectLevelsAndSkillsSummaries) {
          res.projectLevelsAndSkillsSummaries = res.projectLevelsAndSkillsSummaries.map((summary) => addMetaToSummary(summary))
        }
        return res
      }
      return result.data
    })
  }

  const getSkillDependencies = (skillId) => {
    return axios.get(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/skills/${encodeURIComponent(skillId)}/dependencies`, {
      params: getUserIdAndVersionParams()
    }).then((result) => result.data)
  }

  const getDependencyGraphForProject = () => {
    return axios.get(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/dependency/graph`, {
      params: getUserIdAndVersionParams()
    }).then((result) => result.data)
  }

  const getSkillLearningPath = (skillId, crossProjectId) => {
    return axios.get(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/skills/${encodeURIComponent(skillId)}/learningPath`, {
      params: { ...getUserIdAndVersionParams(), crossProjectId, includeBadgeSkills: false }
    }).then((result) => result.data)
  }

  const getUserSkillsRankingDistribution = (subjectId) => {
    const url = subjectId ?
      `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/subjects/${encodeURIComponent(subjectId)}/rankDistribution` :
      `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/rankDistribution`
    const requestParams = getUserIdAndVersionParams()
    requestParams.subjectId = subjectId
    return axios.get(url, {
      params: requestParams
    }).then((result) => result.data)
  }

  const getRankingDistributionUsersPerLevel = (subjectId) => {
    const url = subjectId ?
      `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/subjects/${encodeURIComponent(subjectId)}/rankDistribution/usersPerLevel` :
      `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/rankDistribution/usersPerLevel`;
    return axios.get(url, {
      params: {
        subjectId,
      },
    }).then((result) => result.data);
  }

  const getUserSkillsRanking =(subjectId) => {
    let url = subjectId  ?
      `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/subjects/${encodeURIComponent(subjectId)}/rank` :
      `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/rank`;
    return axios.get(url, {
      params: getUserIdAndVersionParams()
    }).then((result) => result.data);
  }

  const getLeaderboard = (subjectId, type) => {
    let url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/subjects/${encodeURIComponent(subjectId)}/leaderboard?type=${type}`;
    if (!subjectId) {
      url = `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}/leaderboard?type=${type}`;
    }
    return axios.get(url, {
      params: getUserIdAndVersionParams(),
    }).then((result) => result.data);
  }

  const getSkillMediaUrl = (skillId, media, crossProjectId) => {
    const sourcePath = crossProjectId ? `/projects/${encodeURIComponent(crossProjectId)}` : ''
    return `${attributes.serviceUrl}${servicePath}/${encodeURIComponent(attributes.projectId)}${sourcePath}/skills/${encodeURIComponent(skillId)}/${media}`
  }

  const getVideoCaptions = (skillId, crossProjectId, signal) => {
    return axios.get(getSkillMediaUrl(skillId, 'videoCaptions', crossProjectId), {
      signal,
      responseType: 'text',
      timeout: 10000,
      handleError: false,
    }).then((result) => result.data)
  }

  const getVideoTranscript = (skillId, crossProjectId) => {
    return axios.get(getSkillMediaUrl(skillId, 'videoTranscript', crossProjectId))
      .then((result) => result.data);
  }

  const getLoggedInUserInfo = () => {
    return axios.get('/app/userInfo').then((response) => response.data)
  }

  const getTagsForProject = (projectId, includeDisabled = false) => {
    let params = `?includeDisabled=${includeDisabled}`
    return axios
      .get(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(projectId)}/skills/tags${params}`)
      .then((response) => response.data)
  }

  const getTagsForSubject = (projectId, subjectId, includeDisabled = false) => {
    let params = `?includeDisabled=${includeDisabled}`
    return axios
      .get(`${attributes.serviceUrl}${servicePath}/${encodeURIComponent(projectId)}/subjects/${encodeURIComponent(subjectId)}/skills/tags${params}`)
      .then((response) => response.data)
  }

  return {
    getVideoCaptions,
    initializeUserProgress,
    loadUserProjectSummary,
    loadSubjectSummary,
    loadUserSkillsRanking,
    updateSkillHistory,
    getSkillSummary,
    getSkillsGroupSummary,
    getProjectNavigableItems,
    getDescriptions,
    getDescriptionForSkill,
    reportSkill,
    validateApprovalJustification,
    addPrefixToApprovalJustification,
    removeApprovalRejection,
    getBadgeSummaries,
    getBadgeSkills,
    getSkillDependencies,
    getSkillLearningPath,
    getSkillDependenciesGraphForProject: getDependencyGraphForProject,
    getUserSkillsRanking,
    getUserSkillsRankingDistribution,
    getRankingDistributionUsersPerLevel,
    getLeaderboard,
    getVideoTranscript,
    getLoggedInUserInfo,
    getTagsForProject,
    getTagsForSubject,
    getSkillTagSummary,
    getAllProjectSkillTagSummaries
  }
}
