/*
 * Copyright 2020 SkillTree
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
import dayjs from '@/common-components/DayJsCustomizer'

const projectUrl = (projectId) => `/admin/projects/${encodeURIComponent(projectId)}`
const needsQueryUserId = (userId) => /[/\\#?%;]/.test(userId)
const userIdQuery = (userId) => new URLSearchParams({ userId })

function learnerUrl(baseUrl, userId, suffix = '') {
  if (needsQueryUserId(userId)) {
    return `${baseUrl}/learner${suffix}?${userIdQuery(userId)}`
  }
  return `${baseUrl}/users/${encodeURIComponent(userId)}${suffix}`
}

export default {
  ajaxCall(url, params, { handleError = true } = {}) {
    return axios.get(url, { params, handleError }).then((response) => response.data)
  },

  getUserSkillsMetrics(projectId, userId) {
    return axios
      .get(learnerUrl(projectUrl(projectId), userId, '/stats'))
      .then((response) => response.data)
  },

  getUserInfo(projectId, userId) {
    return axios
      .get(learnerUrl(projectUrl(projectId), userId))
      .then((response) => response.data)
  },

  getAvailableVersions(projectId) {
    return axios
      .get(`/app/projects/${encodeURIComponent(projectId)}/versions`)
      .then((response) => response.data)
  },

  getPerformedSkills(projectId, userId, params, options) {
    const baseUrl = projectUrl(projectId)
    const url = needsQueryUserId(userId)
      ? learnerUrl(baseUrl, userId, '/performedSkills')
      : `${baseUrl}/performedSkills/${encodeURIComponent(userId)}`
    return this.ajaxCall(url, params, options)
  },

  bulkDeleteSkillEvents(projectId, userId, skills) {
    return axios.delete(
        learnerUrl(projectUrl(projectId), userId, '/events/bulkDelete'), { data: skills }
    ).then((res) => res.data)
  },
  deleteSkillEvent(projectId, skill, userId) {
    const timestamp = dayjs(skill.performedOn).valueOf()
    return axios
      .delete(
        learnerUrl(`${projectUrl(projectId)}/skills/${encodeURIComponent(skill.skillId)}`, userId, `/events/${timestamp}`)
      )
      .then((res) => res.data)
  },
  deleteAllSkillEvents(projectId, userId) {
    return axios
      .delete(learnerUrl(projectUrl(projectId), userId, '/events'))
      .then((res) => res.data)
  },
  removeUserFromProject(projectId, userId) {
    return axios.delete(
      learnerUrl(projectUrl(projectId), userId),
      { handleError: false }
    ).then((res) => res.data)
  },
  canAccess(projectId, userId) {
    const baseUrl = projectUrl(projectId)
    const url = needsQueryUserId(userId)
      ? learnerUrl(baseUrl, userId, '/access')
      : `${baseUrl}/${encodeURIComponent(userId)}/canAccess`
    return axios.get(url).then((response) => response.data)
  },
  getUserTags(projectId, userId) {
    return axios.get(learnerUrl(projectUrl(projectId), userId, '/tags')).then((response) => response.data)
  },
  archiveUsers(projectId, userIds) {
    return axios.post(`/admin/projects/${encodeURIComponent(projectId)}/users/archive`, { userIds})
        .then((res) => res.data)
  },
  getArchivedUsers(projectId, params) {
    return axios.get(`/admin/projects/${encodeURIComponent(projectId)}/users/archive`, { params } ).then((response) => response.data)
  },
  restoreArchivedUser(projectId, userId) {
    return axios.post(learnerUrl(projectUrl(projectId), userId, '/restore'))
        .then((res) => res.data)
  },
  isUserArchived(projectId, userId) {
    return axios.get(learnerUrl(projectUrl(projectId), userId, '/isArchived'))
        .then((res) => res.data.success)
  },
  getGlobalUserProgress(params) {
    return axios.get(`/app/progress-metrics`, { params }).then((response) => response.data)
  },
  getGlobalSingleUserProgress(userId) {
    const url = needsQueryUserId(userId)
      ? `/app/learner-progress-metrics?${userIdQuery(userId)}`
      : `/app/progress-metrics/${encodeURIComponent(userId)}`
    return axios.get(url).then((response) => response.data)
  },
}
