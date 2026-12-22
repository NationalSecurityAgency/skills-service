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

export default {
  getCustomIconCss(projectId, globalBadgeId, requestConfig = {}) {
    let url
    if (projectId && globalBadgeId) {
      url = `/api/projects/${encodeURIComponent(projectId)}/badges/${encodeURIComponent(globalBadgeId)}/customIconCss`
    } else if (projectId) {
      url = `/api/projects/${encodeURIComponent(projectId)}/customIconCss`
    } else if (globalBadgeId) {
      url = `/api/badges/${encodeURIComponent(globalBadgeId)}/customIconCss`
    }
    if (url) {
      return axios.get(url, requestConfig).then((response) => response.data)
    }
    return new Promise((resolve) => resolve(null))
  }
}
