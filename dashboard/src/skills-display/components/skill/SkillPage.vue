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
import {computed, defineAsyncComponent, onMounted, ref, watch} from 'vue'
import SkillsTitle from '@/skills-display/components/utilities/SkillsTitle.vue'
import {onBeforeRouteLeave, useRoute} from 'vue-router'
import {useSkillsDisplayService} from '@/skills-display/services/UseSkillsDisplayService.js'
import {useSkillsDisplayInfo} from '@/skills-display/UseSkillsDisplayInfo.js'
import SkillProgress from '@/skills-display/components/progress/SkillProgress.vue'
import {useScrollSkillsIntoViewState} from '@/skills-display/stores/UseScrollSkillsIntoViewState.js'
import {useSkillsDisplaySubjectState} from '@/skills-display/stores/UseSkillsDisplaySubjectState.js'
import {useSkillsDisplayAttributesState} from '@/skills-display/stores/UseSkillsDisplayAttributesState.js'
const Prerequisites = defineAsyncComponent(() => import('@/skills-display/components/skill/prerequisites/Prerequisites.vue'))
import SkillAchievementMsg from "@/skills-display/components/progress/celebration/SkillAchievementMsg.vue";
import MarkdownText from "@/common-components/utilities/markdown/MarkdownText.vue";
import SkillNavigation from "@/skills-display/components/utilities/SkillNavigation.vue";
import AchievementAndNextStep from '@/skills-display/components/progress/AchievementAndNextStep.vue'

const attributes = useSkillsDisplayAttributesState()
const skillsDisplayService = useSkillsDisplayService()
const skillsDisplayInfo = useSkillsDisplayInfo()
const scrollIntoViewState = useScrollSkillsIntoViewState()
const route = useRoute()
const skillState = useSkillsDisplaySubjectState()
const skill = computed(() => skillState.skillSummary)
const loadingSkill = ref(true)
const displayGroupDescription = ref(false);
const groupDescription = ref(null);
const loadingDescription = ref(true);
const learningPath = ref({ dependencies: [], nextItems: [], nextAvailableItem: null })
let learningPathRequest = 0

const loadLearningPath = async () => {
  const request = ++learningPathRequest
  learningPath.value = { dependencies: [], nextItems: [], nextAvailableItem: null }
  const skillId = route.params.dependentSkillId || route.params.skillId
  const result = await skillsDisplayService.getSkillLearningPath(skillId, route.params.crossProjectId)
  if (request === learningPathRequest) learningPath.value = result
}

watch(() => [route.params.projectId, route.params.skillId, route.params.dependentSkillId, route.params.crossProjectId], loadLearningPath, { immediate: true })
watch(() => skill.value?.meta?.complete, (complete, previouslyComplete) => {
  if (complete && previouslyComplete === false) loadLearningPath()
})

onBeforeRouteLeave((to) => {
  scrollIntoViewState.jumpToLastViewed = to.name === skillsDisplayInfo.getContextSpecificRouteName('SubjectDetailsPage')
    && to.params.subjectId === skill.value.subjectId
    && !skillsDisplayInfo.isCrossProject()
    && !skillsDisplayInfo.isGlobalBadgeSkillDetails()
})

onMounted( () => {
  loadSkillSummary()
})

watch(() => [route.params.projectId, route.params.skillId, route.params.dependentSkillId, route.params.crossProjectId], () => {
  loadSkillSummary()
});
const groupDescriptionExist = computed(() => skill.value.groupSkillId && skill.value.groupHasDescription === true)
const loadSkillSummary = () => {
  const skillId = skillsDisplayInfo.isDependency() ? route.params.dependentSkillId : route.params.skillId
  skillState.loadSkillSummary(skillId, route.params.crossProjectId, route.params.subjectId)
    .then((summary) => {
      if (!summary) return
      loadingSkill.value = false
      if (skillId && skill.value.projectId && !skillsDisplayInfo.isCrossProject() && !skillsDisplayInfo.isGlobalBadgeSkillDetails()) {
        skillsDisplayService.updateSkillHistory(skill.value.projectId, skillId)
      }
      scrollIntoViewState.setLastViewedSkillId(skillId)

      if(!groupDescription.value && skill.value.groupSkillId && attributes.groupDescriptionsOn) {
        descriptionToggled();
      }

    })
}

const prevNextNavigation = (skillId, groupId) => {
  const params = { skillId, projectId: route.params.projectId, groupId }
  const pageName = groupId ? 'skillDetailsUnderGroup' : 'skillDetails'
  skillsDisplayInfo.routerPush(pageName, params)
}
const prevButtonClicked = () => {
  prevNextNavigation(skillState.skillSummary.prevSkillId, skillState.skillSummary.prevSkillGroupId)
}
const nextButtonClicked = () => {
  prevNextNavigation(skillState.skillSummary.nextSkillId, skillState.skillSummary.nextSkillGroupId)
}

const isLoading = computed(() => loadingSkill.value || skillState.loadingSkillSummary)
const descriptionToggled = () => {
  if(!groupDescription.value && skill.value.groupSkillId) {
    loadingDescription.value = true;
    skillsDisplayService.getDescriptionForSkill(skill.value.groupSkillId).then((res) => {
      groupDescription.value = res.description;
      loadingDescription.value = false;
    })
  }
}

const showNav = computed(() => {
  return skill.value && (skill.value.prevSkillId || skill.value.nextSkillId) && !skillsDisplayInfo.isCrossProject()
})
const groupLink = computed(() => {
  const name = skillsDisplayInfo.getContextSpecificRouteName('skillsGroupDetails')
  const params = { groupId: skill.value.groupSkillId }
  return { name, params }
})
</script>

<template>
  <div>
    <div v-if="!isLoading">
      <skills-title>{{ attributes.skillDisplayName }} Overview</skills-title>
      <Card class="mt-4" :pt="{
        content: { class: 'px-5 pt-5 pb-2' },
        header: { class: 'border-b-1 px-5 py-4' },
        footer: { class: 'border-t-1 px-5 py-4' },
        body: { class: 'p-0!' }
      }">
        <template v-if="showNav" #header>
          <skill-navigation :skill="skill" @prevButtonClicked="prevButtonClicked" @nextButtonClicked="nextButtonClicked" />
        </template>
        <template #content>
          <div v-if="!attributes.groupInfoOnSkillPage && skill.groupName" class="mt-4 p-1 mb-4" data-cy="groupInformationSection">
            <div class="flex">
              <div class="mr-2 mt-1 text-xl">
                <i v-if="skill.groupIconClass" :class="skill.groupIconClass" />
                <i v-else class="fas fa-layer-group" aria-hidden="true"></i>
              </div>
              <div class="flex-1 flex gap-1 items-center text-2xl">
                <div class="items-center">{{ attributes.groupDisplayName }}:</div>
                <router-link :to="groupLink" class="sd-theme-primary-color font-medium" data-cy="groupName">
                  {{ skill.groupName }}
                </router-link>
              </div>
              <div v-if="!attributes.groupDescriptionsOn && groupDescriptionExist">
                <div class="flex flex-row content-center">
                  <label for="groupDescriptionToggleSwitch">
                    <span class="text-muted pr-1 content-center">{{ attributes.groupDisplayName }} Description:</span>
                  </label>
                  <ToggleSwitch v-model="displayGroupDescription" data-cy="toggleGroupDescription" @change="descriptionToggled" inputId="groupDescriptionToggleSwitch" />
                </div>
              </div>
            </div>
            <div class="mt-2 ml-6" v-if="displayGroupDescription || attributes.groupDescriptionsOn" data-cy="groupDescriptionSection">
              <skills-spinner :is-loading="loadingDescription" :size-in-rem="1"/>
              <markdown-text v-if="groupDescription" :text="groupDescription" />
            </div>
          </div>
          <skill-achievement-msg :skill="skill" />
          <div class="card-body text-center text-sm-left">
            <skill-progress :skill="skill">
              <template v-if="skill.meta?.complete" #achievement-row>
                <AchievementAndNextStep :date="skill.achievedOn"
                                        :most-recently-performed-on="skill.mostRecentlyPerformedOn"
                                        :next-available-item="learningPath.nextAvailableItem" />
              </template>
            </skill-progress>
          </div>


        </template>
        <template v-if="showNav" #footer>
          <skill-navigation
            :skill="skill"
            identifier="navFooter"
            :show-paging-info="false"
            @prevButtonClicked="prevButtonClicked"
            @nextButtonClicked="nextButtonClicked" />
        </template>

      </Card>

      <prerequisites :dependencies="learningPath.dependencies" />
    </div>
    <skills-spinner v-if="isLoading" :is-loading="isLoading" class="mt-8" />

  </div>
</template>

<style scoped>
</style>
