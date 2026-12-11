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
import { useRoute } from 'vue-router'
import { computed, ref, toRef, watch } from 'vue'
import { useInitializeUserProgress } from '@/skills-display/UseUserProgressInitialization.js'
import { useSkillsDisplayInfo } from '@/skills-display/UseSkillsDisplayInfo.js'
import { useUserProgressSummaryState } from '@/skills-display/stores/UseUserProgressSummaryState.js'

const props = defineProps({
  preview: { type: Boolean, default: false },
  canInitialize: { type: Boolean, default: true }
})

const route = useRoute()
const displayInfo = useSkillsDisplayInfo()
const { isDashboardProjectOverview } = displayInfo
const { isLoading, contextRevision, progressRevision } = useInitializeUserProgress(toRef(props, 'preview'), toRef(props, 'canInitialize'))
const userProgress = useUserProgressSummaryState()
const summaryReady = ref(false)
const hasLoadedOverviewSummary = ref(false)

watch([isDashboardProjectOverview, isLoading, contextRevision, progressRevision], ([isOverview, loading, context], [, , previousContext], onCleanup) => {
  summaryReady.value = false
  if (!isOverview || loading || context !== previousContext) hasLoadedOverviewSummary.value = false
  if (!isOverview || loading) return

  let active = true
  onCleanup(() => { active = false })
  userProgress.loadUserProgressSummary().then(() => {
    if (active) {
      summaryReady.value = true
      hasLoadedOverviewSummary.value = true
    }
  }).catch(() => {
    // Use the shared request-error handler and leave the overview unmounted.
  })
}, { immediate: true })

const isLoadingProject = computed(() => isDashboardProjectOverview.value && (isLoading.value || !summaryReady.value))
// Error pages do not need initialized progress, unlike the normal display pages.
const isErrorPage = computed(() => route.name === displayInfo.getContextSpecificRouteName('SkillsDisplayErrorPage'))
// Once the overview opens, refreshing its summary should leave the actions and any open dialog mounted.
const showPageActions = computed(() => isDashboardProjectOverview.value
  ? hasLoadedOverviewSummary.value
  : !isLoading.value || isErrorPage.value)
</script>

<template>
  <div class="sd-theme-home" data-cy="skillsDisplayHome">
    <slot v-if="showPageActions" name="page-actions" />
    <div v-if="isLoadingProject" role="status" data-cy="projectOverviewLoading"
         class="flex justify-center py-20">
      <skills-spinner :is-loading="true" aria-hidden="true" />
      <span class="sr-only">Loading…</span>
    </div>
    <skills-spinner v-else-if="isLoading && !isErrorPage" :is-loading="true" class="mt-20"/>
    <router-view v-else :key="`${contextRevision}-${route.name}-${progressRevision}`"/>
  </div>
</template>
