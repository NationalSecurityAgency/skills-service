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
import { computed, ref } from 'vue'
import { useSkillsDisplayThemeState } from '@/skills-display/stores/UseSkillsDisplayThemeState.js'
import SkillsTitle from '@/skills-display/components/utilities/SkillsTitle.vue'
import { useUserProgressSummaryState } from '@/skills-display/stores/UseUserProgressSummaryState.js'
import { useLog } from '@/components/utils/misc/useLog.js'
import ProgressAndRankingOverview from '@/skills-display/components/ProgressAndRankingOverview.vue'
import SubjectTiles from '@/skills-display/components/subjects/SubjectTiles.vue'
import ProjectDescription from '@/skills-display/components/home/ProjectDescription.vue'
import { useSkillsDisplayAttributesState } from '@/skills-display/stores/UseSkillsDisplayAttributesState.js'
import TranscriptCard from '@/skills-display/components/userTranscript/TranscriptCard.vue'
import TagList from "@/skills-display/components/skill/tags/TagList.vue";
import { useUserProgressInitialization } from '@/skills-display/UseUserProgressInitialization.js'
import { useSkillsDisplayInfo } from '@/skills-display/UseSkillsDisplayInfo.js'

const skillsDisplayTheme = useSkillsDisplayThemeState()
const userProgress = useUserProgressSummaryState()
const attributes = useSkillsDisplayAttributesState()
const log = useLog()
const { isProgressPending } = useUserProgressInitialization()
const { isDashboardProjectOverview } = useSkillsDisplayInfo()
const compactView = ref(false)

// The dashboard overview is mounted by SkillsDisplayHome after its summary is ready.
if (!isDashboardProjectOverview.value) {
  if (log.isDebugEnabled()) {
    log.debug(`SkillsDisplay.vue: loading summary for projectId=[${attributes.projectId}]`)
  }
  userProgress.loadUserProgressSummary()
}
const description = computed(() => userProgress.userProgressSummary?.projectDescription)
const showDescription = computed(() =>
  !attributes.isSummaryOnly
  && description.value
  && attributes.displayProjectDescription
)

</script>

<template>
  <div>
    <skills-spinner v-if="!isDashboardProjectOverview" :is-loading="userProgress.loadingUserProgressSummary"/>
    <div v-if="!userProgress.loadingUserProgressSummary">
      <skills-title :back-button="false">{{ skillsDisplayTheme.landingPageTitle }}</skills-title>
      <Card v-if="isProgressPending"
               :pt="{ root: { role: 'status', 'aria-live': 'polite', 'aria-atomic': 'true' }, body: { class: 'p-0!' }, content: { class: 'p-0!' } }"
               class="mt-3"
               data-cy="userProgressLoading">
        <template #content>
          <div class="flex items-start gap-2 px-4 py-3">
            <div class="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-white text-sky-700 dark:bg-sky-900 dark:text-sky-200 sd-theme-background-color sd-theme-primary-color"
                  aria-hidden="true">
              <i class="fas fa-hourglass-half text-xl" />
            </div>
            <div class="min-w-0">
              <div class="text-sm font-semibold leading-5 text-sky-900 dark:text-sky-100 sd-theme-primary-color">Loading your latest progress</div>
              <div class="mt-0.5 text-sm leading-5 text-muted-color">
                You can keep exploring while we sync your points and achievements.
              </div>
            </div>
          </div>
        </template>
      </Card>
      <project-description v-if="showDescription" :description="description" class="mt-4"/>
      <progress-and-ranking-overview class="mt-4" :badges="userProgress.userProgressSummary.badges" @update:compact="compactView = $event" />

      <tag-list class="mt-4" data-cy="skillTagsCard" />

      <subject-tiles class="mt-4" :compact="compactView"/>

      <transcript-card
        v-if="userProgress.userProgressSummary && userProgress.userProgressSummary.totalSkills > 0"
        class="mt-2" />
    </div>



  </div>
</template>

<style scoped>

</style>
