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
import SkillsTitle from '@/skills-display/components/utilities/SkillsTitle.vue'
import {computed, defineAsyncComponent, onMounted, ref, watch} from 'vue'
import { useRoute } from 'vue-router'
import BadgeCatalogItem from '@/skills-display/components/badges/BadgeCatalogItem.vue'
import SkillsProgressList from '@/skills-display/components/progress/SkillsProgressList.vue'
import { useSkillsDisplaySubjectState } from '@/skills-display/stores/UseSkillsDisplaySubjectState.js'
import { useSkillsDisplayInfo } from '@/skills-display/UseSkillsDisplayInfo.js'
import GlobalBadgeProjectLevels from '@/skills-display/components/badges/GlobalBadgeProjectLevels.vue'
const Prerequisites = defineAsyncComponent(() => import('@/skills-display/components/skill/prerequisites/Prerequisites.vue'))
import IconManagerService from '@/components/utils/iconPicker/IconManagerService.js'
import AchievementAndNextStep from '@/skills-display/components/progress/AchievementAndNextStep.vue'
import { useSkillsDisplayService } from '@/skills-display/services/UseSkillsDisplayService.js'

const route = useRoute()
const summaryAndSkillsState = useSkillsDisplaySubjectState()
const skillsDisplayInfo = useSkillsDisplayInfo()
const skillsDisplayService = useSkillsDisplayService()
const learningPath = ref({ dependencies: [], nextItems: [], nextAvailableItem: null })
let learningPathRequest = 0

const loadLearningPath = async () => {
  const request = ++learningPathRequest
  learningPath.value = { dependencies: [], nextItems: [], nextAvailableItem: null }
  if (skillsDisplayInfo.isGlobalBadgePage.value) return
  const result = await skillsDisplayService.getSkillLearningPath(route.params.badgeId)
  if (request === learningPathRequest && Array.isArray(result?.dependencies) && Array.isArray(result?.nextItems)) {
    learningPath.value = result
  }
}

watch(() => [route.params.projectId, route.params.badgeId, skillsDisplayInfo.isGlobalBadgePage.value], loadLearningPath, { immediate: true })

const badge = computed(() => summaryAndSkillsState.subjectSummary)
const isLoading = computed(() => summaryAndSkillsState.loadingBadgeSummary)
watch(() => badge.value?.badgeAchieved, (achieved, previouslyAchieved) => {
  if (achieved && previouslyAchieved === false) loadLearningPath()
})

watch(() => badge.value?.numSkillsAchieved, (achieved, previous) => {
  if (!skillsDisplayInfo.isGlobalBadgePage.value && achieved > previous && !badge.value.badgeAchieved &&
      achieved === badge.value.numTotalSkills) loadBadgeInfo(true)
})

onMounted(() => {
  loadBadgeInfo()
})
watch(() => [route.params.projectId, route.params.badgeId, skillsDisplayInfo.isGlobalBadgePage.value], () => {
  loadBadgeInfo()
});
const loadBadgeInfo = (background = false) => {
  const isGlobalBadge = skillsDisplayInfo.isGlobalBadgePage.value
  summaryAndSkillsState.loadBadgeSummary(route.params.badgeId, isGlobalBadge, true, { background })
    .then((badgeSummary) => {
      if (isGlobalBadge && badgeSummary?.iconClass) {
        IconManagerService.refreshCustomIconCss(null, route.params.badgeId)
      }
    })

}

const locked = computed(() => {
  return badge.value.dependencyInfo && !badge.value.dependencyInfo.achieved;
})
const badgeTitle = computed(() => skillsDisplayInfo.isGlobalBadgePage.value ? 'Global Badge Details' : 'Badge Details')
</script>

<template>
  <div>
    <skills-spinner :is-loading="isLoading" class="mt-20" />

    <div v-if="!isLoading">
      <skills-title>{{ badgeTitle }}</skills-title>

      <Card class="mt-4">
        <template #content>
          <badge-catalog-item :badge="badge">
            <template v-if="!skillsDisplayInfo.isGlobalBadgePage.value && badge.badgeAchieved" #achievement-row>
              <AchievementAndNextStep :date="badge.dateAchieved" :next-available-item="learningPath.nextAvailableItem" />
            </template>
          </badge-catalog-item>
          <Message v-if="locked" icon="fas fa-lock" severity="warn" :closable="false">
            Badge has <Tag>{{ badge.dependencyInfo.numDirectDependents }}</Tag> direct prerequisite(s).
            <span>Please see its prerequisites below.</span>

          </Message>
        </template>
        <template #footer v-if="badge.helpUrl">
          <a :href="badge.helpUrl" target="_blank" rel="noopener" class="btn btn-sm btn-outline-info skills-theme-btn">
            Learn More <i class="fas fa-external-link-alt"></i>
          </a>
        </template>
      </Card>
      <skills-progress-list
        v-if="badge && !(skillsDisplayInfo.isGlobalBadgePage.value && !(summaryAndSkillsState.subjectSummary?.skills?.length > 0))"
        type="badge"
        class="mt-4"
        :badge-is-locked="locked"/>

      <prerequisites :dependencies="skillsDisplayInfo.isGlobalBadgePage.value ? undefined : learningPath.dependencies" />
      <global-badge-project-levels :badge="badge"/>

    </div>
  </div>
</template>

<style scoped>

</style>
