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
import MarkdownText from '@/common-components/utilities/markdown/MarkdownText.vue';
import SelectCorrectAnswer from '@/components/quiz/testCreation/SelectCorrectAnswer.vue';
import QuestionType from '@/skills-display/components/quiz/QuestionType.js';
import { useQuizAttachmentDownload } from '@/skills-display/services/UseQuizAttachmentDownload.js';
import SkillsOverlay from "@/components/utils/SkillsOverlay.vue";
import { useTimeUtils } from "@/common-components/utilities/UseTimeUtils.js";
import {useAppConfig} from "@/common-components/stores/UseAppConfig.js";
import AiConfidenceTag from "@/components/quiz/testCreation/AiConfidenceTag.vue";
import GradingStatusMessage from "@/components/quiz/runsHistory/GradingStatusMessage.vue";
import OverrideTextInputQuestionGradeDialog
  from "@/components/quiz/runsHistory/OverrideTextInputQuestionGradeDialog.vue";

const props = defineProps({
  quizType: String,
  question: Object,
  questionNum: Number,
  showAiGradingMeta: {
    type: Boolean,
    default: false,
  }
})
const emit = defineEmits(['need-to-reload'])

const appConfig = useAppConfig()
const timeUtils = useTimeUtils();

const answerText = ref(props.question.answers[0].answer)
const { attachmentDownloadError, downloadQuizAttachment } = useQuizAttachmentDownload()

const isSingleChoiceType = computed(() => {
  return props.question.questionType === QuestionType.SingleChoice;
})
const isTextInputType = computed(() => {
  return props.question.questionType === QuestionType.TextInput;
})
const isRatingType = computed(() => {
  return props.question.questionType === QuestionType.Rating;
})
const isMatchingType = computed(() => {
  return props.question.questionType === QuestionType.Matching;
})
const isFillInTheBlankType = computed(() => {
  return props.question.questionType === QuestionType.FillInTheBlank;
})
const hasAnswer = computed(() => {
  if (isMatchingType.value) {
    return props.question.answers.find((a) => a.answer?.selectedMatch === null || a.answer?.selectedMatch === undefined || a.answer?.selectedMatch === '') === undefined;
  }
  return props.question.answers.find((a) => a.isSelected === true) !== undefined;
})
const needsGrading = computed(() => {
  return props.question.needsGrading
})
const aiGradingInfo = computed(() => {
  if (!appConfig.enableOpenAIIntegration || !props.question || props.question.length === 0) {
    return null
  }
  return props.question.answers[0]?.aiGradingStatus
})

const doShowAiGradingMeta = computed(() => appConfig.enableOpenAIIntegration && props.showAiGradingMeta)
const showAiGradedTag = computed(() => doShowAiGradingMeta.value && needsGrading.value && props.question.aiGradingConfigured && !aiGradingInfo.value?.failed)
const isWrong = computed(() => {
  return hasAnswer.value && !needsGrading.value && !props.question.isCorrect
})
const isSurvey = computed(() => {
  return props.quizType === 'Survey';
})
const surveyScore = computed(() => {
  const answer = props.question.answers.find((a) => a.isSelected === true);
  return Number(answer?.answer);
})
const numberOfStars = computed(() => {
  return props.question.answers ? props.question.answers.length : 3;
})
const manuallyGradedInfo = computed(() => {
  if (!props.question || props.question.length === 0) {
    return null
  }
  return props.question.answers[0].gradingResult
})
const isAiGraded = computed(() => {
  return manuallyGradedInfo.value?.graderUserId === 'ai-grader'
})
const showOverrideGradeDialog = ref(false)
const openOverrideGradeDialog = () => {
  showOverrideGradeDialog.value = true
}
const onGradeOverridden = (res) => {
  emit('need-to-reload', res)
}
</script>

<template>
  <div data-cy="questionDisplayCard">
    <div :data-cy="`questionDisplayCard-${questionNum}`">
      <div class="flex items-center gap-2">
        <div v-if="needsGrading" class="flex flex-row" data-cy="noAnswer">
          <Tag severity="warn" class="uppercase" data-cy="needsGradingTag"><i class="fas fa-user-check mr-1" aria-hidden="true"></i> Needs Grading</Tag>
        </div>
        <div v-if="showAiGradedTag">
          <Tag severity="info">
            <div class="flex items-center gap-1" data-cy="queuedForAiGradingTag">
              <i class="fa-solid fa-wand-magic-sparkles" aria-hidden="true"></i>
              <div>Queued for {{ appConfig.aiLabel }} grading</div>
            </div>
          </Tag>
        </div>

      </div>
      <grading-status-message :question="question" />

      <div v-if="!hasAnswer" class="flex flex-row" data-cy="noAnswer">
        <Tag severity="warn">No Answer</Tag>
      </div>
      <div class="flex flex-row flex-wrap gap-0 mb-4">
        <div class="col-auto py-4 pr-2">
          <SkillsOverlay :show="!isSurvey && isWrong" opacity="0">
            <template #overlay>
              <i class="fa fa-ban text-red-500" style="font-size: 2.1rem; opacity: 0.8"
                 data-cy="wrongAnswer"></i>
            </template>
            <Tag severity="primary" :aria-label="`Question number ${questionNum}`">{{ questionNum }}</Tag>
          </SkillsOverlay>
        </div>
        <div class="flex flex-col flex-1 items-start px-2 py-1">
          <div class="flex flex-1">
            <MarkdownText
                :text="question.question"
                :instance-id="`question_${question.id}`"
                data-cy="questionDisplayText"/>
          </div>
          <div v-if="!isTextInputType && !isRatingType && !isMatchingType && !isFillInTheBlankType">
            <div v-for="(a, index) in question.answers" :key="a.id" class="flex flex-row flex-wrap mt-1 pl-1">
              <div class="flex items-center justify-center pb-1" :data-cy="`answerDisplay-${index}`">
                <SelectCorrectAnswer v-model="a.isSelected"
                                     :name="`answers[${index}].isSelected`"
                                     :read-only="true"
                                     :is-radio-icon="isSingleChoiceType"
                                     :markIncorrect="!isSurvey && hasAnswer && a.isConfiguredCorrect !== a.isSelected"
                                     font-size="1.3rem"/>
              </div>
              <div class="flex items-center justify-center ml-2 pb-1">
                <div class="answerText" :data-cy="`answer-${index}_displayText`">{{ a.answer }}</div>
              </div>
            </div>
          </div>
          <div v-if="isFillInTheBlankType">
            <div v-for="(a, index) in question.answers" :key="a.id" class="flex mt-1 pl-1 flex-row items-baseline">
              <i v-if="a.answer.isCorrect === 'CORRECT'" class="far text-primary fa-check-square" style="font-size: 1.3rem;"></i>
              <i v-if="a.answer.isCorrect === 'WRONG'" class="fa fa-ban text-red-500" style="font-size: 1.1rem;"></i>
              {{ a.answer.answerText }}
            </div>
          </div>
          <div v-if="isRatingType" class="flex">
            <Rating class="flex-initial py-4 px-6" v-model="surveyScore" :stars="numberOfStars" readonly :cancel="false"/>
          </div>
          <div v-if="isTextInputType" class="border border-surface-300 dark:border-surface-500 rounded-border p-4 w-full" data-cy="TextInputAnswer"
               @click.capture="downloadQuizAttachment" @auxclick.capture="downloadQuizAttachment">
            <MarkdownText
                :text="answerText"
                :instance-id="`${question.id}_answer`"/>
            <Message v-if="attachmentDownloadError" severity="error" :closable="false" class="mt-2">
              {{ attachmentDownloadError }}
            </Message>
          </div>

          <div v-if="isMatchingType">
            <InlineMessage v-if="!hasAnswer" data-cy="noAnswerYet">Answer is not provided yet</InlineMessage>
            <div v-else class="flex gap-2">
              <ul>
                <li v-for="(answer, index) in question.answers"
                    :key="answer.id"
                    :data-cy="`term-${index}`"
                    class="min-h-[3rem] px-3 py-1 flex items-center mb-2">{{ answer.answer.term }}:</li>
              </ul>
              <ul>
                <li v-for="(answer, index) in question.answers"
                    :key="answer.id"
                    :class="{
                      'bg-red-50 border-red-200 dark:bg-red-900 text-red-950 dark:text-red-100': !answer.isSelected && isWrong,
                      'bg-green-50 border-green-200 dark:bg-green-800 text-green-950 dark:text-green-100': !(!answer.isSelected && isWrong),
                    }"
                    :aria-label="`Answer ${answer.matchedAnswer} is ${!answer.isSelected && isWrong ? 'wrong' : 'correct'}`"
                    :data-cy="`match-${index}`"
                    class="min-h-[3rem] items-center mb-2 border-2 rounded px-3 py-1 flex gap-2">
                  <i v-if="!answer.isSelected && isWrong" class="fas fa-ban text-red-500" aria-hidden="true" data-cy="matchIsWrong"></i>
                  <i v-else class="fas fa-check text-green-500" aria-hidden="true" data-cy="matchIsCorrect"></i>
                  <span data-cy="matchVal">{{ answer.answer.selectedMatch }}</span>
                </li>
              </ul>
            </div>
          </div>
          <div v-if="manuallyGradedInfo" class="mt-4 w-full border p-4 rounded-border border-surface sd-theme-primary-color" data-cy="manuallyGradedInfo">

            <div class="flex gap-1 items-start mb-4">
            <div class="text-xl font-semibold flex-1">
              <div v-if="isAiGraded" class="flex gap-2" data-cy="aiGraded">
                <Avatar icon="fa-solid fa-wand-magic-sparkles" shape="circle" class="bg-indigo-600! text-purple-100!" aria-hidden="true"/>
                <div>{{ appConfig.aiLabel }} Graded</div>
              </div>
              <div v-else class="flex gap-2" data-cy="adminGraded">
                <Avatar icon="fa-solid fa-pen-to-square" shape="circle" class="bg-teal-600! text-teal-100!" aria-hidden="true"/>
                <div>Manually Graded</div>
              </div>
            </div>
            <div v-if="isTextInputType && !needsGrading && showAiGradingMeta">
              <SkillsButton :id="`overrideGradeBtn-q${question.id}`"
                            :track-for-focus="true"
                            label="Override Grade"
                            icon="fa-solid fa-pen-to-square"
                            size="small"
                            data-cy="overrideGradeBtn"
                            @click="openOverrideGradeDialog"/>
            </div>
            </div>

            <div class="flex gap-4">
              <div class="flex-1" data-cy="grader">Grader:
                {{ isAiGraded
                  ? `${appConfig.aiLabel} Assistant`
                  : (manuallyGradedInfo.graderUserIdForDisplay || manuallyGradedInfo.graderUserId) }}
              </div>
              <div>On: {{ timeUtils.formatDate(manuallyGradedInfo.gradedOn) }}</div>
            </div>
            <div class="mt-4">Feedback:</div>
            <div v-if="manuallyGradedInfo.feedback" class="border border-surface-300 dark:border-surface-500 rounded-border border-dashed p-4 mt-1">
              <MarkdownText
                  data-cy="feedback"
                  :text="manuallyGradedInfo.feedback"
                  :instance-id="`${question.id}_feedback`"
                  :data-cy="`feedbackDisplayText_q${question.id}`"/>
            </div>

            <div v-if="doShowAiGradingMeta && typeof(manuallyGradedInfo.aiConfidenceLevel) === 'number'" class="mt-3">
              <div class="flex gap-2 items-center"><span>{{ appConfig.aiLabel }} Confidence Level:</span>
                <div class="flex gap-2 items-center">
                  <span class="font-bold" data-cy="gradeResConfidence">{{ manuallyGradedInfo.aiConfidenceLevel }}%</span>
                  <ai-confidence-tag :confidence-percent="manuallyGradedInfo.aiConfidenceLevel" />
                </div>
              </div>
            </div>
          </div>

        </div>
      </div>
    </div>
    <override-text-input-question-grade-dialog v-model="showOverrideGradeDialog" :question="question" @grade-overridden="onGradeOverridden"/>
  </div>
</template>

<style scoped>
pre {
  overflow-x: auto;
  white-space: pre-wrap;
  white-space: -moz-pre-wrap;
  white-space: -pre-wrap;
  white-space: -o-pre-wrap;
  word-wrap: break-word;
}
</style>
