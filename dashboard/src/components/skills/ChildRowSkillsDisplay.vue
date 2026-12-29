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
import {computed, onMounted, ref, watch} from 'vue'
import Badge from 'primevue/badge'
import Card from 'primevue/card'
import InputGroup from 'primevue/inputgroup'
import InputGroupAddon from 'primevue/inputgroupaddon'
import LoadingContainer from '@/components/utils/LoadingContainer.vue'
import SkillsService from '@/components/skills/SkillsService'
import {useNumberFormat} from '@/common-components/filter/UseNumberFormat.js'
import SkillReuseIdUtil from '@/components/utils/SkillReuseIdUtil'
import MediaInfoCard from '@/components/utils/cards/MediaInfoCard.vue'
import {useTimeWindowFormatter} from '@/components/skills/UseTimeWindowFormatter.js'
import {useProjConfig} from '@/stores/UseProjConfig.js'
import MarkdownText from '@/common-components/utilities/markdown/MarkdownText.vue'
import LinkToSkillPage from '@/components/utils/LinkToSkillPage.vue'
import {useRoute} from 'vue-router'
import SelfReportType from "@/components/skills/selfReport/SelfReportType.js";
import GenerateQuizDialog2 from '@/common-components/utilities/learning-conent-gen/GenerateQuizDialog2.vue'
import QuizService from '@/components/quiz/QuizService.js'
import {useAppConfig} from '@/common-components/stores/UseAppConfig.js'
import { useSubjectSkillsState } from '@/stores/UseSubjectSkillsState.js'
import SlidesService from '@/components/slides/SlidesService.js'
import VideoService from '@/components/video/VideoService.js'

const appConfig = useAppConfig()
const config = useProjConfig()
const timeWindowFormatter = useTimeWindowFormatter()
const numberFormat = useNumberFormat()
const route = useRoute()
const props = defineProps({
  skill: {
    type: Object,
    required: true
  },
  loadSkillAsync: {
    type: Boolean,
    default: false
  }
})

const loading = ref(true)
const skillInfo = ref({})
const projectId = computed(() => route.params.projectId)
const skillsState = useSubjectSkillsState()

onMounted(() => {
  loadSkill()
})


watch(() => props.skill,
  () => {
    loadSkill()
  },
  { deep: true })

// computed
// const skillId = computed(() => {
//   return SkillReuseIdUtil.removeTag(skillInfo.value.skillId)
// })

const totalPoints = computed(() => {
  return skillInfo.value.totalPoints
  // return NumberFilter(skillInfo.value.totalPoints);
})

const description = computed(function markDownDescription() {
  if (skillInfo.value && skillInfo.value.description) {
    return skillInfo.value.description
  }
  return null
})

const hasQuizReferences = ref(false)
const loadingQuizReferences = ref(false)
watch(() => [projectId.value, skillInfo.value.skillId, description.value,
  skillInfo.value.selfReportingType, appConfig.enableOpenAIIntegration], async ([projId, skillId, desc, selfReportType, aiEnabled], previous, onCleanup) => {
  hasQuizReferences.value = false
  loadingQuizReferences.value = false
  if (!aiEnabled || !skillId || desc || (selfReportType && selfReportType !== 'Disabled')) return

  let active = true
  onCleanup(() => { active = false })
  loadingQuizReferences.value = true
  const [slides, video] = await Promise.allSettled([
    SlidesService.getSkillSettings(projId, skillId, { handleError: false }),
    VideoService.getVideoSettings(projId, skillId, true, { handleError: false }),
  ])
  if (!active) return
  hasQuizReferences.value = !!(
    (slides.status === 'fulfilled' && slides.value?.isInternallyHosted && slides.value?.internallyHostedAttachmentUuid) ||
    (video.status === 'fulfilled' && (video.value?.captions?.trim() || video.value?.transcript?.trim()))
  )
  loadingQuizReferences.value = false
})

const selfReportingTitle = computed(() => {
  if (!skillInfo.value.selfReportingType) {
    return 'Disabled'
  }

  if (skillInfo.value.selfReportingType === 'Quiz') {
    return skillInfo.value.quizType
  }

  if (skillInfo.value.selfReportingType === 'HonorSystem') {
    return 'Honor System'
  }

  return skillInfo.value.selfReportingType
})

const rootHelpUrl = computed(() => {
  if (!config.projConfigRootHelpUrl || skillInfo.value?.helpUrl?.toLowerCase()?.startsWith('http')) {
    return null
  }
  if (config.projConfigRootHelpUrl.endsWith('/')) {
    return config.projConfigRootHelpUrl.substring(0, config.projConfigRootHelpUrl.length - 1)
  }
  return config.projConfigRootHelpUrl
})

const helpUrl = computed(() => {
  if (!skillInfo.value?.helpUrl) {
    return null
  }
  const rootHelpUrlSetting = rootHelpUrl.value
  if (rootHelpUrlSetting) {
    return `${rootHelpUrlSetting}${skillInfo.value.helpUrl}`
  }
  return skillInfo.value.helpUrl
})

const isImported = computed(() => {
  return skillInfo.value && skillInfo.value.copiedFromProjectId && skillInfo.value.copiedFromProjectId.length > 0 && !skillInfo.value.reusedSkill
})

const isReused = computed(() => {
  return skillInfo.value && skillInfo.value.reusedSkill
})

const isDisabled = computed(() => {
  return skillInfo.value && !skillInfo.value.enabled
})

// methods
const loadSkill = () => {
  loading.value = true
  if (!props.loadSkillAsync) {
    skillInfo.value = props.skill
    loading.value = false
  } else {
    SkillsService.getSkillDetails(props.skill.projectId, props.skill.subjectId, props.skill.skillId)
      .then((response) => {
        skillInfo.value = response
      })
      .finally(() => {
        loading.value = false
      })
  }
}

const skillIdOfTheOriginalSkill = computed(() => SkillReuseIdUtil.removeTag(skillInfo.value.skillId))
const showGenerateQuizDialog = ref(false)
const saveQuizForSkill = async (generatedQuiz) => {
  const quizDef = await createQuizDef()
  await QuizService.updateQuizDef(quizDef);
  const savePromises = generatedQuiz.map(question =>
      QuizService.saveQuizQuestionDef(quizDef.quizId, question)
  );
  await Promise.all(savePromises);
  skillInfo.value.quizId = quizDef.quizId;
  skillInfo.value.quizName = quizDef.name;
  skillInfo.value.quizType = quizDef.type;
  skillInfo.value.selfReportingType = quizDef.type;
  skillInfo.value.selfReportEnabled = true
  SkillsService.saveSkill( {
    ...skillInfo.value
  }).then(() => {
    const subjectSkillState = skillsState.subjectSkills.find((item) => item.skillId === skillInfo.value.skillId)
    if (subjectSkillState) {
      subjectSkillState.quizId = quizDef.quizId;
      subjectSkillState.quizName = quizDef.name;
      subjectSkillState.quizType = quizDef.type;
      subjectSkillState.selfReportingType = quizDef.type;
      subjectSkillState.selfReportEnabled = true
    }
  })
}
const createQuizDef = async () => {
  const randomId = Date.now().toString(36) + Math.random().toString(36).substring(2);
  const quizId = `${skillInfo.value.skillId}Quiz`;
  const name = `${skillInfo.value.name} Quiz`
  const type = 'Quiz'
  const quizIdExists = await QuizService.checkIfQuizIdExist(quizId)
  const quizNameExists = await QuizService.checkIfQuizNameExist(name)
  return {
    quizId: quizIdExists ? `${quizId}${randomId}` : quizId,
    name: quizNameExists ? `${name}${randomId}` : name,
    type
  }
}
const generateQuizDialogRef = ref(null)
const onDialogShow = () => {
  generateQuizDialogRef.value.generateQuizFromDescription(description.value)
}
</script>

<template>
  <loading-container class="child-row" v-bind:is-loading="loading" :data-cy="`childRowDisplay_${skillInfo.skillId}`">
    <div v-if="isImported" class="mt-4 alert alert-info" header="Skill Catalog">
      This skill was <b>imported</b> from the
      <Badge class=""><i class="fas fa-book pr-1"></i> CATALOG</Badge>
      and was initially
      defined in the <b class="text-primary">{{ skillInfo.copiedFromProjectName }}</b> project.
      This skill is
      <Badge>Read-Only</Badge>
      and can only be edited in the <b class="text-primary">{{ skillInfo.copiedFromProjectName }}</b> project
    </div>
    <div v-if="isReused" class="mt-4 alert alert-info" header="Skill Catalog" data-cy="reusedAlert">
      This skill is a
      <Badge class="text-uppercase"><i class="fas fa-recycle" aria-hidden="true"></i> reused</Badge>
      copy
      of another skill in this project and can only be edited from the
      <link-to-skill-page
        :project-id="skillInfo.projectId"
        :skillId="skillIdOfTheOriginalSkill"
        link-label="Original Skill" data-cy="linkToTheOriginalSkill" />
      <!--      <link-to-skill-page v-if="skillId" :project-id="skillInfo.projectId" :skill-id="skillId"-->
      <!--                          link-label="Original Skill" data-cy="linkToTheOriginalSkill"/>-->
      .
    </div>
    <Message v-if="isImported && isDisabled" severity="warn" icon="fa fa-exclamation-triangle" data-cy="skillDisabledWarning" :closable="false">
      <i class="fas fa-exclamation-circle"></i> This skill is <b>disabled</b> because import was not finalized yet.
    </Message>
    <Message v-if="!isImported && isDisabled" severity="warn" icon="fa fa-exclamation-triangle" data-cy="skillDisabledWarning" :closable="false">
      This skill is <b>disabled</b> because it's visibility is set to hidden.
    </Message>
    <div class="flex flex-col gap-3">
    <div class="flex flex-col lg:flex-row gap-3 h-full">
      <div class="flex-1">
        <media-info-card
          class="h-full"
          :title="`${numberFormat.pretty(totalPoints)} Points`"
          icon-class="fas fa-calculator text-success"
          data-cy="skillOverviewTotalpoints">
          <strong>{{ numberFormat.pretty(skillInfo.pointIncrement) }}</strong> points <i
          class="fa fa-times text-muted mr-2" aria-hidden="true" />
          <strong> {{ numberFormat.pretty(skillInfo.numPerformToCompletion) }}</strong> repetition<span
          v-if="skillInfo.numPerformToCompletion>1">s</span> to Completion
        </media-info-card>
      </div>
      <div class="flex-1">
        <media-info-card
            class="h-full"
          :title="timeWindowFormatter.timeWindowTitle(skillInfo)"
          icon-class="fas fa-hourglass-half text-info"
          data-cy="skillOverviewTimewindow">
          {{ timeWindowFormatter.timeWindowDescription(skillInfo) }}
        </media-info-card>
      </div>
    </div>
    <div class="flex flex-col xl:flex-row gap-3 h-full">
      <div class="flex-1">
        <media-info-card
            class="h-full"
          :title="`Version # ${skillInfo.version}`"
          icon-class="fas fa-code-branch text-warning"
          data-cy="skillOverviewVersion">
          Versioning allows adding new skills without affecting existing software.
          It is relevant when using the skills-client library to visualize skills display and user rankings.
        </media-info-card>
      </div>
      <div class="flex-1">
        <media-info-card
            class="h-full"
          :title="`Self Report: ${selfReportingTitle}`"
          icon-class="fas fa-laptop skills-color-selfreport"
          data-cy="selfReportMediaCard">
          <template #right-of-title  v-if="skillInfo.selfReportingType && skillInfo.selfReportingType !== 'Disabled' && SelfReportType.isQuizOrSurvey(skillInfo.selfReportingType)">
            <router-link :to="{ name:'Questions', params: { quizId: skillInfo.quizId } }" data-cy="buttonToQuiz">
              <SkillsButton
                  :label="`View ${skillInfo.quizType}`"
                  icon="fa-solid fa-spell-check"
                  size="small"/>
            </router-link>
          </template>
          <div v-if="skillInfo.selfReportingType && skillInfo.selfReportingType !== 'Disabled'">
            Users can <b>self report</b> this skill
            <span v-if="skillInfo.selfReportingType === 'Approval'">and will go into an <b
              class="text-primary">approval</b> queue.</span>
            <span v-if="skillInfo.selfReportingType === 'HonorSystem'">and will apply <b class="text-primary">immediately</b>.</span>
            <span v-if="skillInfo.selfReportingType === 'Quiz'">and points will be awarded after the
              <router-link
                  class="underline"
                  data-cy="linkToQuiz"
                :to="{ name:'Questions', params: { quizId: skillInfo.quizId } }"
              >{{ skillInfo.quizName }}</router-link> {{ skillInfo.quizType
              }} is {{ skillInfo.quizType === 'Survey' ? 'completed' : 'passed' }}!
            </span>
          </div>
          <div v-else>
            Self reporting is <b class="text-primary">disabled</b> for this skill.
            <p v-if="loadingQuizReferences" role="status" data-cy="quizReferenceLoading" class="mt-2">Checking saved skill references…</p>
            <div v-if="(description || hasQuizReferences) && appConfig.enableOpenAIIntegration" class="mt-2">
              <span class="mr-2">Generate a Quiz for this skill using {{ appConfig.aiLabel}} </span>
              <SkillsButton icon="fa-solid fa-wand-magic-sparkles"
                            :label="appConfig.aiLabel"
                            size="small"
                            data-cy="generateQuizBtn"
                            @click="showGenerateQuizDialog = true"/>
            </div>
          </div>
          <generate-quiz-dialog2
              :skill-context="{ projectId: route.params.projectId, skillId: skill.skillId }"
              v-if="showGenerateQuizDialog"
              ref="generateQuizDialogRef"
              v-model="showGenerateQuizDialog"
              @generated-quiz="saveQuizForSkill"
              @show="onDialogShow" />
        </media-info-card>
      </div>
    </div>
    </div>

    <Card class="mt-2">
      <template #title>
        Description
      </template>
      <template #content>
        <markdown-text
          v-if="description"
          :text="description"
          :instance-id="skill.skillId"
          data-cy="skillOverviewDescription" />
        <p v-else class="text-muted">
          Not Specified
        </p>
      </template>
    </Card>

    <InputGroup class="mt-4">
      <InputGroupAddon>
        <div class="input-group-text text-surface-700 dark:text-surface-100"><i class="fas fa-link mr-1" aria-hidden="true" /> Help URL:</div>
      </InputGroupAddon>
      <div class="p-inputtext p-component">
        <div v-if="helpUrl">
          <a :href="helpUrl" target="_blank" rel="noopener" class="skill-url" data-cy="skillOverviewHelpUrl">
            <span v-if="rootHelpUrl" class="bg-surface-200 dark:bg-surface-600 border-surface-50 dark:border-surface-800 border-x-2 rounded-border"
                  aria-label="Root Help URL was configured in the project's settings.">
              <i class="fas fa-cogs"></i> {{ rootHelpUrl }}</span>{{ skillInfo.helpUrl }}
          </a>
          <div v-if="rootHelpUrl" class="mt-1 text-xs">
            ** Root Help URL was configured in the project's settings.
          </div>
        </div>
        <div v-else>Not Specified</div>
      </div>
    </InputGroup>

    <Message
      v-if="skillInfo.sharedToCatalog"
      icon="fas fa-book"
      :closable="false"
      data-cy="exportedToCatalogCard">
        This skill was exported to the <strong>CATALOG</strong>.
        Please visit
        <router-link :to="{ name:'SkillsCatalog', params: { projectId: skill.projectId} }" data-cy="navigateToSkillCatalog">Skill Catalog</router-link>
        page to manage exported skills.
    </Message>

  </loading-container>
</template>

<style scoped></style>
