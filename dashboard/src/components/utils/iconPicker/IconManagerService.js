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

import CustomIconService from '@/components/icons/CustomIconService.js'

const defaultBadgeIconClass = 'fas fa-award'

const createCustomIconStyleElementIfNotExist = (projectId) => {
  const head = document.getElementsByTagName('head')[0]

  const lookupId = `skill-custom-icons${projectId ? `-${projectId}` : ''}`
  let existingStyles = document.getElementById(lookupId)
  if (!existingStyles) {
    existingStyles = document.createElement('style')
    existingStyles.id = lookupId
    existingStyles.type = 'text/css'
    head.appendChild(existingStyles)
  }

  return existingStyles
}

export default {
  getIconSetIndexes() {
    return axios.get('/public/iconSetIndexes').then((response) => response.data)
  },
  getIconIndex(projectId, badgeId) {
    if (projectId || badgeId) {
      let url = `/app/projects/${encodeURIComponent(projectId)}/customIcons`
      if (!projectId) {
        url = `/admin/badges/${encodeURIComponent(badgeId)}/icons/customIcons`
      }
      return axios.get(url).then((response) => response.data)
    } else {
      return new Promise((resolve) => resolve([]))
    }
  },
  deleteIcon(iconName, projectId, badgeId) {
    let url = `/admin/projects/${encodeURIComponent(projectId)}/icons/${iconName}`
    if (!projectId) {
      url = `/admin/badges/${encodeURIComponent(badgeId)}/icons/${iconName}`
    }
    return axios.delete(url)
  },
  addCustomIconCSS(css) {
    const existingStyles = createCustomIconStyleElementIfNotExist()
    existingStyles.innerText += css
  },
  refreshCustomIconCss(projectId, globalBadgeId, requestConfig = {}) {
    const existingStyles = createCustomIconStyleElementIfNotExist(globalBadgeId ? `global-badge-${globalBadgeId}` : projectId)
    return CustomIconService.getCustomIconCss(projectId, globalBadgeId, requestConfig).then((response) => {
      if (response) {
        existingStyles.innerText = response
      }
      return response
    })
  },
  async loadGlobalBadgeIcon(projectId, badge, serviceUrl) {
    // Uploaded icons use a badge ID followed by the alphanumeric filename (IconCssNameUtil).
    const prefix = `${badge.badgeId}-`
    if (!badge.iconClass?.startsWith(prefix) || !/^[a-z0-9]+$/i.test(badge.iconClass.slice(prefix.length))) {
      return badge
    }

    const css = await this.refreshCustomIconCss(projectId, badge.badgeId, { baseURL: serviceUrl, handleError: false }).catch(() => null)
    return css?.includes(`.${badge.iconClass} {`) ? badge : { ...badge, iconClass: defaultBadgeIconClass }
  },
  findUsages(projectId, iconClass) {
    if (projectId) {
      const url = `/admin/projects/${encodeURIComponent(projectId)}/icons/${iconClass}/usage`
      return axios.get(url).then((response) => response.data)
    } else {
      return new Promise((resolve) => resolve([]))
    }
  }
}
