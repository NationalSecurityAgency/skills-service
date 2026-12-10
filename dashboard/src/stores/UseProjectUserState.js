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
import { defineStore } from 'pinia'
import { shallowReactive, shallowRef } from 'vue'
import UsersService from '@/components/users/UsersService.js'

export const useProjectUserState = defineStore('projectUserState', () => {

  const activeUser = shallowRef(null)

  const activateUser = (projectId, userId) => {
    const user = shallowReactive({ projectId, userId, stats: null, latestRequest: 0 })
    activeUser.value = user
    return () => {
      if (activeUser.value === user) {
        activeUser.value = null
      }
    }
  }

  const getActiveUser = (projectId, userId) => {
    const user = activeUser.value
    return user && user.projectId === projectId && user.userId === userId ? user : null
  }

  const getUserStats = (projectId, userId) => getActiveUser(projectId, userId)?.stats

  const loadUserDetailsState = async (projectId, userId) => {
    const user = getActiveUser(projectId, userId)
    if (!user) {
      return
    }
    const request = ++user.latestRequest
    const stats = await UsersService.getUserSkillsMetrics(projectId, userId)
    if (activeUser.value === user && request === user.latestRequest) {
      user.stats = stats
    }
  }

  return {
    activateUser,
    getUserStats,
    loadUserDetailsState
  }

})
