/*
Copyright 2025 SkillTree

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
import {computed, onMounted, ref} from 'vue'
import {useRoute} from "vue-router";
import MarkdownText from "@/common-components/utilities/markdown/MarkdownText.vue";
import {useImgHandler} from "@/common-components/utilities/learning-conent-gen/UseImgHandler.js";
import {useInstructionGenerator} from "@/common-components/utilities/learning-conent-gen/UseInstructionGenerator.js";
import {useDescriptionValidatorService} from "@/common-components/validators/UseDescriptionValidatorService.js";
import {useAppConfig} from "@/common-components/stores/UseAppConfig.js";
import AiPromptDialog from "@/common-components/utilities/learning-conent-gen/AiPromptDialog.vue";
import SelectCorrectAnswer from "@/components/quiz/testCreation/SelectCorrectAnswer.vue";
import SkillsSpinner from "@/components/utils/SkillsSpinner.vue";
import {useQuizConfig} from '@/stores/UseQuizConfig.js'
import QuestionTypeDropDown from "@/components/quiz/testCreation/QuestionTypeDropDown.vue";
import QuestionType from "@/skills-display/components/quiz/QuestionType.js";
import AssistantGenUtil from "@/common-components/utilities/learning-conent-gen/AssistantGenUtil.js";
import {useLog} from "@/components/utils/misc/useLog.js";
import {validateGeneratedBlanks} from "@/common-components/utilities/learning-conent-gen/ValidateGeneratedBlanks.js";

const model = defineModel()
const props = defineProps({
  questionType: Object,
  existingQuestion: Object,
  communityValue: {
    type: String,
    default: null
  },
  editTypeDisabled: {
    type: Boolean,
    default: false
  }
})
const emit = defineEmits(['question-generated'])
const route = useRoute()
const imgHandler = useImgHandler()
const appConfig = useAppConfig()
const quizConfig = useQuizConfig()
const instructionsGenerator = useInstructionGenerator()
const log = useLog()

const extractedImageState = { hasImages: false, extractedImages: null, }

const aiPromptDialogRef = ref(null)
onMounted(() => {
  const welcomeMsg = props.existingQuestion ?
      'I noticed you\'ve already started and can help you refine and enhance! \n\nFor example, you could type `proofread` or `rewrite with more detail`. The more **specific** you are, the better I can assist you!'
      : 'Hi there! I\'m excited to help you craft a new question. Please share some `details` about what you have in mind.'

  aiPromptDialogRef.value.addWelcomeMsg(welcomeMsg)
  lastGeneratedQuestionInfo.value = props.existingQuestion
})

const createPromptInstructions = (userEnterInstructions) => {
  let instructionsToSend = ''
  if (lastGeneratedQuestionInfo.value) {
    const question = lastGeneratedQuestionInfo.value.question
    const extractedImagesRes = imgHandler.extractImages(question)
    const questionForPrompt = {
      ...lastGeneratedQuestionInfo.value,
      question: extractedImagesRes.hasImages ? extractedImagesRes.processedText : question
    }
    const instructionsToKeepPlaceholders = extractedImagesRes.hasImages? imgHandler.instructionsToKeepPlaceholders() : ''
    instructionsToSend = instructionsGenerator.singleQuestionInstructions(userEnterInstructions, props.questionType.selectedType, questionForPrompt, instructionsToKeepPlaceholders)
    if (extractedImagesRes.hasImages) {
      extractedImageState.extractedImages = extractedImagesRes.extractedImages
    }
  } else {
    instructionsToSend = instructionsGenerator.singleQuestionInstructions(userEnterInstructions, props.questionType.selectedType)
  }

  return instructionsToSend
}

const createFollowOnConvoInstructions = (userEnterInstructions) => {
  if (lastGeneratedQuestionInfo.value
      && props.questionType.selectedType.id !== lastGeneratedQuestionInfo.value.questionTypeId) {
    return instructionsGenerator.updateSingleQuestionTypeChangedInstructions(userEnterInstructions, lastGeneratedQuestionInfo.value.questionTypeId, props.questionType.selectedType)
  }
  return instructionsGenerator.followOnConvoInstructions(userEnterInstructions)
}

const upToStartOfAnswers = ref('')
const answersFound = ref(false)
const answersString = ref('')
const questionsTitle = '### Question:'
const answersTitle = '### Answers:'
const lastGeneratedQuestionInfo = ref(null)
const isGenerating = ref(false)
const handleGeneratedChunk = (chunk) => {
  isGenerating.value = true
  let append = true
  let chunkToSend = chunk

  if (!answersFound.value) {
    upToStartOfAnswers.value += chunk
    const questionStarted = upToStartOfAnswers.value.indexOf(questionsTitle) !== -1

    // Check if we've found the answers section
    const answersIndex = upToStartOfAnswers.value.indexOf(answersTitle)
    if (answersIndex !== -1) {
      // Split at the start of answers
      const beforeAnswers = upToStartOfAnswers.value.substring(0, answersIndex)
      const afterAnswers = upToStartOfAnswers.value.substring(answersIndex)

      // Update values
      upToStartOfAnswers.value = beforeAnswers
      answersString.value = afterAnswers
      answersFound.value = true

      const lookFor = chunkToSend.indexOf(questionsTitle) !== -1 ? 'Answers:' : ':'
      const colonIndex = chunkToSend.indexOf(lookFor);
      chunkToSend = (questionStarted && colonIndex !== -1) ? chunkToSend.substring(0, colonIndex+lookFor.length+1).trim() : chunkToSend;
    }
  } else {
    // Once we've found answers, append all new chunks to answersString
    answersString.value += chunk
    append = false
  }

  return {
    append,
    chunk: chunkToSend
  }
}

const cleanJsonString = (jsonString) => {
  // Strip only an outer Markdown fence; preserve code and URLs inside JSON strings.
  return jsonString.trim().replace(/^```(?:json)?\s*\r?\n([\s\S]*?)\r?\n```\s*$/i, '$1').trim()
};

const handleGenerationCompleted = (generated) => {
  if (log.isDebugEnabled()) {
    log.debug(`GenerateSingleQuestionDialog.vue: handleGenerationCompleted: upToStartOfAnswers=[${upToStartOfAnswers.value}], answersString=[${answersString.value}]`)
  }

  // The streaming handler already separates the answers section. Keep all question
  // content, including Markdown headings and comments inside fenced code examples.
  const questionMatch = /### Question:\s*([\s\S]+)/.exec(upToStartOfAnswers.value)
  if (!questionMatch) {
    throw new Error(`Invalid response format for question text=[${upToStartOfAnswers.value}]`);
  }
  const {genValue, getValueNotes} = AssistantGenUtil.handleWhatChangedSection(answersString.value)
  const answersToParse = genValue
  const generateValueChangedNotes = getValueNotes



  const answersMatch = /### Answers:([\s\S]+)/.exec(answersToParse);
  if (!answersMatch) {
    throw new Error(`Invalid response format for answers=[${answersToParse}]`);
  }
  try {
    const answers = QuestionType.isTextInput(props.questionType.selectedType?.id) ? [] : JSON.parse(cleanJsonString(answersMatch[1].trim()))
    // Retain mappings because raw assistant history keeps placeholders for follow-ups.
    const { text: question } = imgHandler.reinsertImages(questionMatch[1].trim(), extractedImageState.extractedImages, appConfig.descriptionMaxLength)
    imgHandler.validateGeneratedImages(question)
    // Build the preview from the validated question with canonical heading separators.
    // Preserve formatting within the question, including fenced code examples.
    const generatedValue = `${questionsTitle}\n\n${question}\n\n${answersTitle}`
    if (QuestionType.isFillInTheBlank(props.questionType.selectedType?.id)) {
      try {
        validateGeneratedBlanks(question, answers, appConfig.maxAnswersPerQuizQuestion, appConfig.aiLabel)
      } catch (error) {
        // These validation messages explain how to correct the generated question.
        error.userMessage = error.message
        throw error
      }
    }

    const generatedInfo = {
      question,
      answers: answers,
      questionTypeId: props.questionType.selectedType?.id
    }
    lastGeneratedQuestionInfo.value = generatedInfo
    isGenerating.value = false
    return {
      generatedValue,
      generateValueChangedNotes,
      generatedInfo
    }
  } catch (e) {
    console.error(e)
    const error = new Error(`Failed to process generated question: ${e.message}`, { cause: e })
    error.userMessage = e.userMessage || `The ${appConfig.aiLabel} returned answers in an invalid format. Please ask it to regenerate the question with a valid JSON array of answers.`
    throw error
  } finally {
    answersFound.value = false
    answersString.value = ''
    upToStartOfAnswers.value = ''
  }
}

const useGenerated = (historyItem) => {
  emit('question-generated', historyItem.generatedInfo)
}
const validateBeforeApply = (historyItem) => imgHandler.validateGeneratedImages(historyItem.generatedInfo.question)

const validationService = useDescriptionValidatorService()
const handleAddPrefix = async (historyItem, missingPrefix) => {
  const result = await validationService.addPrefixToInvalidParagraphs(historyItem.generatedInfo.question, missingPrefix)
  return {
    ...historyItem,
    generatedInfo: { ...historyItem.generatedInfo, question: result.newDescription }
  }
}

const communityValue = computed(() => {
  let res = appConfig.defaultCommunityDescriptor
  if (props.allowCommunityElevation) {
    if (props.userCommunity) {
      res = props.userCommunity
    } else {
      if (route.params.quizId) {
        res = quizConfig.quizCommunityValue;
      }
    }
  }
  return res
})

const generationFailed = () => {
  answersFound.value = false
  answersString.value = ''
  upToStartOfAnswers.value = ''
  isGenerating.value = false
}

const questionTypeSelectionDisabled = computed(() => {
  return isGenerating.value || (appConfig.openAiDisableSingleQuestionTypeChange && !!lastGeneratedQuestionInfo.value) || props.editTypeDisabled;
})
</script>

<template>
  <ai-prompt-dialog
      ref="aiPromptDialogRef"
      v-model="model"
      :create-instructions-fn="createPromptInstructions"
      :create-follow-on-convo-instructions-fn="createFollowOnConvoInstructions"
      :chunk-handler-fn="handleGeneratedChunk"
      :generation-completed-fn="handleGenerationCompleted"
      :add-prefix-fn="handleAddPrefix"
      :validate-before-apply-fn="validateBeforeApply"
      @use-generated="useGenerated"
      @generation-failed="generationFailed"
      :community-value="communityValue"
  >
    <template #aboveChatHistory>
      <div class="pb-5">
        <label>Question Type:</label>
        <Message v-if="editTypeDisabled" class="mb-2" severity="error" data-cy="disabledAiMsg" :closable="false">The question type can not be changed as there are currently answers to this question waiting to be graded</Message>
        <question-type-drop-down
            name="genQuestionType"
            data-cy="genQuestionTypeSelector"
            v-model="questionType.selectedType"
            :options="questionType.options"
            :ignore-vee-validate="true"
            :disabled="questionTypeSelectionDisabled"
        />
      </div>
    </template>
    <template #generatedValue="{ historyItem }">
      <markdown-text :text="historyItem.generatedValue"
                     data-cy="generatedSegment"
                     :instanceId="`${historyItem.id}-desc`"/>
      <div v-if="historyItem.isGenerating && answersFound && !historyItem.generatedInfo?.answers" class="flex mt-2">
        <skills-spinner :is-loading="answersFound" :size-in-rem="2"/>
      </div>
      <!--      must not use local variables as there can be more than 1 history item-->
      <div v-if="historyItem.generatedInfo?.answers" class="mt-2 flex flex-col gap-2" data-cy="generatedAnswers">
        <div v-if="QuestionType.isTextInput(historyItem.generatedInfo?.questionTypeId)">
            <Textarea
                style="resize: none"
                class="w-full"
                placeholder="Users will be required to enter text."
                disabled
                aria-hidden="true"
                data-cy="textAreaPlaceHolder"
                rows="2"/>
        </div>
        <div v-else-if="QuestionType.isMatching(historyItem.generatedInfo?.questionTypeId)">
          <div v-for="(answer, index) in historyItem.generatedInfo?.answers" :key="index">
            <div v-if="answer.multiPartAnswer" class="flex flex-row gap-3" :data-cy="`answer-${index}`">
              <div :data-cy="`answer-${index}-term`">
                {{ answer.multiPartAnswer.term }}
              </div>
              <div>
                <i class="fas fa-arrow-right text-gray-500 dark:text-gray-400" aria-hidden="true"></i>
              </div>
              <div :data-cy="`answer-${index}-value`">
                {{ answer.multiPartAnswer.value }}
              </div>
            </div>
            <hr v-if="index < historyItem.generatedInfo?.answers.length - 1"
                class="mt-3 border-t border-dashed border-gray-300 dark:border-gray-600"/>
          </div>
        </div>
        <div v-else-if="QuestionType.isFillInTheBlank(historyItem.generatedInfo?.questionTypeId)">
          <div v-for="(a, index) in historyItem.generatedInfo?.answers" :key="a.id" class="flex mt-1 pl-1 flex-row items-baseline">
            <i v-if="a.isCorrect" class="far text-primary fa-check-square" style="font-size: 1.3rem;"></i>
            <i v-if="!a.isCorrect" class="fa fa-ban text-red-500" style="font-size: 1.1rem;"></i>
            {{ a.answer }}
          </div>
        </div>
        <div v-else  v-for="(answer, index) in historyItem.generatedInfo?.answers" :key="index" class="flex gap-1 items-start">
          <select-correct-answer
              v-model="answer.isCorrect"
              :read-only="true"
              :is-radio-icon="QuestionType.isSingleChoice(historyItem.generatedInfo?.questionTypeId)"
              font-size="1.5rem"
              :name="`ans${index}`"/>
          <div>{{ answer.answer }}</div>
        </div>
      </div>
    </template>
  </ai-prompt-dialog>
</template>

<style scoped>

</style>
