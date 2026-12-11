/*
Copyright 2024 SkillTree

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    https://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
*/
<script setup>
import { ref, shallowRef, computed, watch, provide } from 'vue'
import ProjectPageHeader from "@/components/utils/pages/ProjectPageHeader.vue";
import Navigation from '@/components/utils/Navigation.vue'
import { useRoute } from 'vue-router'
import { useProjectUserState } from '@/stores/UseProjectUserState.js'
import UsersService from '@/components/users/UsersService.js'
import { useAppConfig } from '@/common-components/stores/UseAppConfig.js'

const route = useRoute()
const projectUserState = useProjectUserState()
const appConfig = useAppConfig()

const isLoading = ref(true)
const isUserArchived = ref(false)
const userTitle = ref( '')
const userIdentity = shallowRef(null)
const tags = ref( '')

provide('userIdentity', userIdentity)

const headerOptions = computed(() => {
  const stats = projectUserState.getUserStats(route.params.projectId, route.params.userId)
  return {
    icon: 'fas fa-user skills-color-users',
    title: `USER: ${userTitle.value}`,
    subTitle: `ID: ${userIdentity.value?.userIdForDisplay || route.params.userId}`,
    stats: stats ? [{
      label: 'Skills',
      count: stats.numSkills,
      icon: 'fas fa-graduation-cap skills-color-skills',
    }, {
      label: 'Points',
      count: stats.userTotalPoints,
      icon: 'far fa-arrow-alt-circle-up skills-color-points',
    }] : [],
  }
})

const navItems = computed(() => {
  return [
    { name: 'Client Display', iconClass: 'fa-user skills-color-skills', page: 'SkillsDisplaySkillsDisplayPreviewProject' },
    { name: 'Performed Skills', iconClass: 'fa-award skills-color-events', page: 'UserSkillEvents' },
  ];
})

const processUserTags = (userTags) =>{
  const userPageTags = appConfig.userPageTagsToDisplay;
  const tags = [];
  if (userPageTags) {
    const tagSections = userPageTags.split('|');
    tagSections.forEach((section) => {
      const [key, label] = section.split('/');
      tags.push({
        key, label,
      });
    });
  }

  const processedTags = [];
  tags.forEach((tag) => {
    const userTag = userTags.filter((ut) => ut.key === tag.key);
    if (userTag) {
      const values = userTag.map((ut) => ut.value);
      if (values.length > 0) {
        processedTags.push({ label: tag.label, key: tag.key, value: values });
      }
    }
  });
  return processedTags;
}

watch([() => route.params.projectId, () => route.params.userId], async ([projectId, userId], _, onCleanup) => {
  isLoading.value = true
  userIdentity.value = null
  userTitle.value = userId || ''
  isUserArchived.value = false
  tags.value = []
  if (!projectId || !userId) {
    return
  }

  const deactivateUser = projectUserState.activateUser(projectId, userId)
  let active = true
  onCleanup(() => {
    active = false
    deactivateUser()
  })
  const isCurrent = () => active && projectId === route.params.projectId && userId === route.params.userId

  const userDetails = UsersService.getUserInfo(projectId, userId).then((result) => {
    if (isCurrent()) {
      userIdentity.value = { projectId, routeUserId: userId, userId: result.userId, userIdForDisplay: result.userIdForDisplay }
      userTitle.value = result.first && result.last ? `${result.first} ${result.last}` : result.userIdForDisplay
    }
  })
  const archivedStatus = UsersService.isUserArchived(projectId, userId).then((result) => {
    if (isCurrent()) {
      isUserArchived.value = result
    }
  })
  const userTags = appConfig.userPageTagsToDisplay
    ? UsersService.getUserTags(projectId, userId).then((result) => {
      if (isCurrent()) {
        tags.value = processUserTags(result)
      }
    })
    : undefined
  const metrics = projectUserState.loadUserDetailsState(projectId, userId)

  await Promise.allSettled([userDetails, archivedStatus, userTags, metrics])
  if (isCurrent()) {
    isLoading.value = false
  }
}, { immediate: true })

</script>

<template>
<div>
  <project-page-header :loading="isLoading" :options="headerOptions">
    <template #right-of-header>
      <Tag class="ml-2" data-cy="archivedUserTag" severity="danger" v-if="isUserArchived"><i class="fas fa-archive mr-1" aria-hidden="true"/>Archived</Tag>
    </template>
    <template #subSubTitle v-if="tags">
        <span v-for="(tag, index) in tags" :key="index" data-cy="userTagHeader">
          <span class="text-muted">{{tag.label}}: </span>
          <span v-for="(value, vIndex) in tag.value" :key="vIndex">
            <router-link
                :to="{ name: 'UserTagMetrics', params: { projectId: route.params.projectId, tagKey: tag.key, tagFilter: value } }"
                class="text-info mb-0 pb-0 preview-card-title"
                :aria-label="`View metrics for ${value}`" role="link">{{ value }}</router-link>
              <span v-if="vIndex < tag.value.length - 1">, </span>
          </span>
          <span v-if="index < tags.length - 1">; </span>
        </span>
    </template>
  </project-page-header>

  <navigation v-if="!isLoading" :nav-items="navItems">
  </navigation>
</div>
</template>

<style scoped>

</style>
