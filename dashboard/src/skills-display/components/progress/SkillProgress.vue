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
import SkillProgressNameRow from '@/skills-display/components/progress/skill/SkillProgressNameRow.vue'
import { useRoute } from 'vue-router'
import { computed, ref, watch, onMounted } from 'vue'
import { useSkillsDisplayInfo } from '@/skills-display/UseSkillsDisplayInfo.js'
import SkillsSummaryCards from '@/skills-display/components/progress/SkillsSummaryCards.vue'
import MarkdownText from '@/common-components/utilities/markdown/MarkdownText.vue'
import SkillOverviewFooter from '@/skills-display/components/skill/SkillOverviewFooter.vue'
import SkillProgressBar from '@/skills-display/components/progress/skill/SkillProgressBar.vue'
import AchievementDate from '@/skills-display/components/skill/AchievementDate.vue'
import SkillBadgesAndTags from '@/skills-display/components/progress/skill/SkillBadgesAndTags.vue'
import { useSkillsDisplayAttributesState } from '@/skills-display/stores/UseSkillsDisplayAttributesState.js'
import CatalogImportStatus from '@/skills-display/components/progress/CatalogImportStatus.vue'
import PartialPointsAlert from '@/skills-display/components/skill/PartialPointsAlert.vue'
import SkillVideo from '@/skills-display/components/progress/SkillVideo.vue';
import dayjs from 'dayjs';
import {useStorage} from "@vueuse/core";
import {useSkillsAnnouncer} from "@/common-components/utilities/UseSkillsAnnouncer.js";
import SkillSlides from "@/skills-display/components/progress/SkillSlides.vue";
import SkillFlashCards from "@/skills-display/components/progress/SkillFlashCards.vue";
import SelfReportType from "@/components/skills/selfReport/SelfReportType.js";

const props = defineProps({
  skill: Object,
  showDescription: {
    type: Boolean,
    default: true
  },
  enableDrillDown: {
    type: Boolean,
    default: false
  },
  subjectId: {
    type: String,
    required: false
  },
  badgeId: {
    type: String,
    required: false
  },
  type: {
    type: String,
    default: 'subject'
  },
  childSkillHighlightString: {
    type: String,
    default: ''
  },
  badgeIsLocked: {
    type: Boolean,
    default: false,
    required: false
  },
  videoCollapsedByDefault: {
    type: Boolean,
    default: false,
    required: false
  },
  expandGroups: {
    type: Boolean,
    default: false,
    required: false
  },
  index: {
    type: Number,
    default: -1
  }
})
const emit = defineEmits(['add-tag-filter', 'points-earned', 'reset-group-expansion'])
const route = useRoute()
const announcer = useSkillsAnnouncer()
const skillsDisplayInfo = useSkillsDisplayInfo()
const attributes = useSkillsDisplayAttributesState()

const skillOverviewFooter = ref(null)

const buildToRoute = () => {
  if (!props.enableDrillDown || !(props.skill.isSkillType || props.skill.isSkillsGroupType)) {
    return null
  }
  let name = 'skillDetails'
  const query = {}
  const params = props.skill.isSkillsGroupType ? { groupId: props.skill.skillId } : { skillId: props.skill.skillId }

  if (skillsDisplayInfo.isGlobalBadgePage.value && route.params.badgeId) {
    params.badgeId = route.params.badgeId
    name = 'globalBadgeSkillDetails'
    if (props.skill.crossProject) {
      name = 'globalBadgeSkillDetailsUnderAnotherProject'
      params.crossProjectId = props.skill.projectId
      params.dependentSkillId = props.skill.skillId
    }
  }
  else if (route.params.subjectId || route.params.badgeId || route.params.tagId) {
    params.subjectId = route.params.subjectId || props.skill.subjectId
    if (!params.subjectId && props.type === 'tag') {
      return null
    }
    if (props.skill.isSkillsGroupType) {
      name = 'skillsGroupDetails'
    } else if (props.skill.groupSkillId) {
      params.groupId = props.skill.groupSkillId
      name = 'skillDetailsUnderGroup'
    }
  } else if (props.skill.crossProject && props.skill.projectId) {
    params.crossProjectId = props.skill.projectId
  }
  name = skillsDisplayInfo.getContextSpecificRouteName(name)
  return { name, params, query }
}
const toRoute = buildToRoute()

const isSkillsGroupWithChildren = computed(() => {
  return props.skill?.isSkillsGroupType && props.skill?.children && props.skill?.children.length > 0
})
const childSkillsInternal = computed(() => {
  return isSkillsGroupWithChildren.value ? props.skill.children.map((item) => ({ ...item, childSkill: true })) : []
})
const isSkillLocked = computed(() => {
  let hasBadgeDependency = false;
  const sk = props.skill;
  if (sk.badgeDependencyInfo && sk.badgeDependencyInfo.length > 0) {
    if (sk.badgeDependencyInfo.find((item) => !item.achieved)) {
      hasBadgeDependency = true;
    }
  }
  return (sk.dependencyInfo && !sk.dependencyInfo.achieved) || hasBadgeDependency;
})
const shouldDisplayLock = computed(() => {
  if(isSkillComplete.value) {
    return false;
  } else {
    return isSkillLocked.value;
  }
})
const pointsEarned = (pts) => {
  props.skill.mostRecentlyPerformedOn = dayjs()
  skillOverviewFooter.value.updateEarnedPoints({pointsEarned: pts})
  emit('points-earned', pts);
}

const isSkillComplete = computed(() => props.skill && props.skill.meta && props.skill.meta.complete)
const storageKey = computed(() => props.skill.projectId + '-' + props.skill.skillId + '-expanded')
const expanded = useStorage(storageKey.value, true)
const toggleRow = () => {
  expanded.value = !expanded.value;
  announcer.polite(`Group ${props.skill.skill} has been ${expanded.value ? 'expanded' : 'collapsed'}`);
  emit('reset-group-expansion')
}
watch(() => props.expandGroups, (newValue) => {
  if(newValue !== null && props.skill.type === 'SkillsGroup') {
    expanded.value = newValue
  }
})

const skillDispNameLower = computed(() => attributes.skillDisplayName.toLowerCase())
const projDispNameLower = computed(() => attributes.projectDisplayName.toLowerCase())
const canSkillBeSelfReported = computed(() => SelfReportType.isSelfReportType(props.skill.selfReporting.type))
const sourceSkillUrl = computed(() => {
  const { projectId, subjectId, groupSkillId, skillId } = props.skill
  const projectUrl = `${import.meta.env.BASE_URL}progress-and-rankings/projects/${encodeURIComponent(projectId)}`
  if (!subjectId) return projectUrl
  const groupPath = groupSkillId ? `/groups/${encodeURIComponent(groupSkillId)}` : ''
  return `${projectUrl}/subjects/${encodeURIComponent(subjectId)}${groupPath}/skills/${encodeURIComponent(skillId)}`
})
</script>

<template>
  <div class="text-left skills-theme-skills-progress" data-cy="skillProgress">
    <div v-if="skill.crossProject && !skillsDisplayInfo.isGlobalBadgePage.value" class="flex gap-4 flex-wrap">
      <div class="flex-1">
        <div class="text-xl"><span class="text-muted-color italic" data-cy="crossProjName">{{ attributes.projectDisplayName }}:</span> {{ skill.projectName }}</div>
      </div>
      <div class="">
        <div class="text-xl"><i class="fa fa-vector-square" aria-hidden="true"/> Cross-{{ attributes.projectDisplayName }} {{ attributes.skillDisplayName }}</div>
      </div>
    </div>
    <Message v-if="skill.readOnly || (skill.crossProject && !isSkillComplete && !canSkillBeSelfReported && !skillsDisplayInfo.isGlobalBadgePage.value)"
             icon="fas fa-hands-helping"
             data-cy="crossProjAlert" :closable="false">
      <template v-if="skill.readOnly">
        This {{ skillDispNameLower }} is read-only here. Visit
        <a :href="sourceSkillUrl" class="font-semibold underline" data-cy="readOnlySkillSourceLink"
           :target="skillsDisplayInfo.isSkillsClientPath() ? '_blank' : undefined" rel="noopener">{{ skill.projectName }}</a>
        to complete this {{ skillDispNameLower }}.
      </template>
      <template v-else>
        This {{  skillDispNameLower }} is shared from another {{ projDispNameLower}}. Visit the <strong>{{ skill.projectName }}</strong> {{ projDispNameLower}} to complete this skill.
      </template>
    </Message>

    <skill-progress-name-row
      :skill="skill"
      :badge-is-locked="badgeIsLocked"
      :to-route="toRoute"
      :is-expanded="expanded"
      @toggle-row="toggleRow"
      :index="index"
      :child-skill-highlight-string="childSkillHighlightString"
      :type="type" />
    <Message v-if="skill.points == null" :closable="false" data-cy="skillProgressUnavailable">
      Learner progress is unavailable in this view.
    </Message>
    <div v-else class="mt-1">
      <router-link
        v-if="toRoute"
        :to="toRoute"
        tabindex="-1"
        :aria-label="`Navigate to ${skill.skill}`">
        <div class="relative">
          <skill-progress-bar data-cy="skillProgressBar"
                              :is-locked="shouldDisplayLock"
                              class="border border-transparent hover:border-orange-700 rounded-border"
                              :skill="skill" />

        </div>
      </router-link>
      <skill-progress-bar
        v-else
        :skill="skill"
        :is-locked="shouldDisplayLock"
        data-cy="skillProgressBar" />

      <!--        <progress-bar :skill="skill" v-on:progressbar-clicked="skillClicked"-->
      <!--                      :badge-is-locked="badgeIsLocked"-->
      <!--                      :bar-size="skill.groupId ? 12 : 22"-->
      <!--                      :class="{ 'skills-navigable-item' : allowDrillDown }" />-->
    </div>
    <slot name="achievement-row" />
    <skill-badges-and-tags :skill="skill" />
    <div v-if="showDescription || (skill.type === 'SkillsGroup' && attributes.groupDescriptionsOn)"
         :data-cy="`skillDescription-${skill.skillId}`">

      <div v-if="skill.type === 'SkillsGroup'">
        <p class="skills-text-description text-primary mt-4" style="font-size: 0.9rem;">
          <markdown-text
            :instance-id="`skillDescription-${skill.skillId}`"
            v-if="skill.description && skill.description.description"
            :text="skill.description.description" />
        </p>
      </div>
      <div v-if="skill.type === 'Skill'">
        <div v-if="isSkillLocked && skill.dependencyInfo" class="text-center text-muted locked-text">
          *** {{ attributes.skillDisplayName }} has
          <Tag>{{ skill.dependencyInfo.numDirectDependents }}</Tag>
          direct prerequisite(s).
          <span v-if="enableDrillDown">Click <i class="fas fa-lock icon"></i> to see its prerequisites.</span>
          <span v-else>Please see its prerequisites below.</span>
          ***
        </div>
        <p v-if="skill.subjectName" class="text-secondary mt-4">
          {{ attributes.subjectDisplayName }}: {{ skill.subjectName }}
        </p>

        <achievement-date
          v-if="skill && skill.achievedOn && !$slots['achievement-row']"
          :date="skill.achievedOn" class="mt-2" />

        <partial-points-alert v-if="!enableDrillDown && skill.points != null" :skill="skill" :is-locked="isSkillLocked" />
        <skills-summary-cards v-if="!isSkillLocked && skill.points != null" :skill="skill" class="mt-4" />
        <catalog-import-status :skill="skill" />
        <skill-video v-if="skill"
                     :skill="skill"
                     :is-locked="isSkillLocked"
                     :video-collapsed-by-default="videoCollapsedByDefault"
                     @points-earned="pointsEarned"
                     class="mt-2" />
        <skill-slides v-if="skill"
                      :skill="skill"
                      class="mt-2"
        />
        <skill-flash-cards v-if="skill"
                           :skill="skill"
                           class="mt-4"
        />
        <p class="skills-text-description text-primary mt-4" style="font-size: 0.9rem;">
          <markdown-text
            :instance-id="`skillDescription-${skill.skillId}`"
            v-if="skill.description && skill.description.description"
            :text="skill.description.description" />
        </p>

        <div>
          <skill-overview-footer ref="skillOverviewFooter" :skill="skill" />
        </div>
      </div>
    </div>

    <div v-if="skill.isSkillsGroupType && childSkillsInternal && expanded" class="ml-2 mt-4 sm:ml-6">
      <div v-for="(childSkill, index) in childSkillsInternal"
           :key="`group-${skill.skillId}_skill-${childSkill.skillId}`"
           :id="`skillRow-${childSkill.skillId}`"
           class="py-4"
      >
        <!--        @points-earned="onChildSkillPointsEarned"-->
        <skill-progress
          :id="`group-${skill.skillId}_skillProgress-${childSkill.skillId}`"
          :skill="childSkill"
          :subjectId="subjectId"
          :badgeId="badgeId"
          :type="type"
          :enable-drill-down="true"
          :show-description="showDescription"
          :child-skill-highlight-string="childSkillHighlightString"
          :data-cy="`group-${skill.skillId}_skillProgress-${childSkill.skillId}`"
          :index="index"
        ></skill-progress>
      </div>
    </div>

  </div>
</template>

<style scoped>

</style>
