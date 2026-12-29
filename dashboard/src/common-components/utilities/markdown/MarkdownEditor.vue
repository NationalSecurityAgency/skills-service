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
import {computed, inject, onMounted, ref} from 'vue'
import { restrictedMarkdownImagesKey } from '@/common-components/utilities/markdown/MarkdownImagePolicy.js'
import {useField} from 'vee-validate'
import ToastUiEditor from '@/common-components/utilities/markdown/ToastUiEditor.vue'
import MarkdownText from "@/common-components/utilities/markdown/MarkdownText.vue";
import fontSize from 'tui-editor-plugin-font-size'
import "tui-editor-plugin-font-size/dist/tui-editor-plugin-font-size.css";
import {useCommonMarkdownOptions} from '@/common-components/utilities/markdown/UseCommonMarkdownOptions.js'
import {useMarkdownAccessibilityFixes} from '@/common-components/utilities/markdown/UseMarkdownAccessibilityFixes.js'
import {useSkillsAnnouncer} from '@/common-components/utilities/UseSkillsAnnouncer.js'
import {useByteFormat} from '@/common-components/filter/UseByteFormat.js'
import {useAppConfig} from '@/common-components/stores/UseAppConfig.js'
import FileUploadService from '@/common-components/utilities/FileUploadService.js'
import {useThemesHelper} from '@/components/header/UseThemesHelper.js'
import {useDebounceFn} from '@vueuse/core'
import {useLog} from "@/components/utils/misc/useLog.js";
import {useRoute, useRouter} from "vue-router";
import {useProjectCommunityReplacement} from "@/components/customization/UseProjectCommunityReplacement.js";
import {useProjConfig} from "@/stores/UseProjConfig.js";
import {useQuizConfig} from "@/stores/UseQuizConfig.js";
import {useSkillsDisplayInfo} from "@/skills-display/UseSkillsDisplayInfo.js";
import {useSkillsDisplayAttributesState} from "@/skills-display/stores/UseSkillsDisplayAttributesState.js";
import {useDescriptionValidatorService} from "@/common-components/validators/UseDescriptionValidatorService.js";
import PrefixControls from "@/common-components/utilities/markdown/PrefixControls.vue";
import GenerateDescriptionDialog1
  from "@/common-components/utilities/learning-conent-gen/GenerateDescriptionDialog1.vue";
import GenerateDescriptionType from "@/common-components/utilities/learning-conent-gen/GenerateDescriptionType.js";
import InsertTableDialog from '@/common-components/utilities/markdown/InsertTableDialog.vue'
import {normalizeLineEndings} from '@/common-components/utilities/markdown/MarkdownPasteUtils.js'
import InputSanitizer from '@/components/utils/InputSanitizer.js'

const appConfig = useAppConfig()
const quizConfig = useQuizConfig()
const projConfig = useProjConfig()
const skillsDisplayInfo = useSkillsDisplayInfo()
const skillDisplayAttributes = useSkillsDisplayAttributesState()
const router = useRouter()
const route = useRoute()
const projectCommunityReplacement = useProjectCommunityReplacement()
const log = useLog()

const props = defineProps({
  value: String,
  name: {
    type: String,
    required: true
  },
  id: {
    type: String,
    required: false,
  },
  resizable: {
    type: Boolean,
    default: true
  },
  allowAttachments: {
    type: Boolean,
    default: true
  },
  allowInsertImages: {
    type: Boolean,
    default: true
  },
  label: {
    type: String,
    default: 'Description'
  },
  showLabel: {
    type: Boolean,
    default: true
  },
  labelClass: {
    type: String,
    default: ''
  },
  markdownHeight: {
    type: String,
    default: '300px'
  },
  placeholder: {
    type: String,
    default: ''
  },
  useHtml: {
    type: Boolean,
    default: false
  },
  disabled: {
    type: Boolean,
    default: false
  },
  uploadUrl: {
    type: String,
    default: null
  },
  userCommunity: {
    type: String,
    default: null
  },
  allowCommunityElevation: {
    type: Boolean,
    default: false
  },
  requestCommunityElevation: {
    type: Boolean,
    default: false
  },
  prefixInvalidParagraphs: Function,
  disableAiPrompt: {
    type: Boolean,
    default: false
  },
  aiPromptType: {
    type: String,
    default: GenerateDescriptionType.Skill,
    validator: (value) => {
      return GenerateDescriptionType.AllTypes.includes(value)
    }
  }
})
const emit = defineEmits(['value-changed', 'attachment-uploading'])
const themeHelper = useThemesHelper()
const idForToastUIEditor = props.id || props.name
//  build editor options
const toolbarItems = [
  ['heading', 'bold', 'italic', 'strike'],
  ['hr', 'quote'],
  ['ul', 'ol', 'indent', 'outdent'],
  props.allowInsertImages ? ['table', 'image', 'link'] : ['table', 'link'],
  ['code', 'codeblock'],
  ['scrollSync']
]
if (props.allowAttachments) {
  toolbarItems[3].splice(3, 0, {
    name: 'attachFile',
    tooltip: 'Attach files',
    command: 'attachFile',
    className: 'attachment-button toastui-editor-toolbar-icons fa fa-paperclip',
    style: { backgroundImage: 'none' }
  })
}
const options = {
  hideModeSwitch: false,
  usageStatistics: false,
  autofocus: false,
  placeholder: props.placeholder,
  toolbarItems,
  plugins: [fontSize],
}
const announcer = useSkillsAnnouncer()
const commonOptions = useCommonMarkdownOptions(inject(restrictedMarkdownImagesKey, false))
const markdownAccessibilityFixes = useMarkdownAccessibilityFixes()
const editorOptions = Object.assign(commonOptions.markdownOptions, options)

const { value, errorMessage } = useField(() => props.name)
if (value === undefined || value == null) {
  value.value =  ''
}
const toastuiEditor = ref(null)
const fileInputRef = ref(null)
const attachmentError = ref('')

const moveCursorToStart = () => {
  return toastuiEditor.value.invoke('moveCursorToStart')
}
const insertText = (newValue) => {
  return toastuiEditor.value.invoke('insertText', newValue)
}
const markdownText = () => {
  return toastuiEditor.value.invoke('getMarkdown')
}
const htmlText = () => {
  return InputSanitizer.sanitize(toastuiEditor.value.invoke('getHTML'))
}
const focusOnMarkdownEditor = () => {
  return toastuiEditor.value.invoke('focus')
}
const addFileLink = (linkUrl, linkText) => {
  toastuiEditor.value.invoke('exec', 'addLink', { linkUrl, linkText })
}
const callSetMarkdownText = (newText) => {
  return toastuiEditor.value.invoke('setMarkdown', newText)
}
const showInsertTableDialog = ref(false)
const insertTable = (dimensions) => {
  if (dimensions.rows > 0 && dimensions.cols > 0) {
    toastuiEditor.value.invoke('exec', 'addTable', {
      rowCount: parseInt(dimensions.rows, 10),
      columnCount: parseInt(dimensions.cols, 10)
    })
  }
}

const handlePasteAsText = (event) => {
  if (props.disabled) {
    log.debug('MarkdownEditor is disabled, ignoring paste event')
    return
  }

  // the actual context of the editor is within <p> tags and NOT an <input> tag
  const isPasteIntoToolbarDialog =  event.target instanceof HTMLInputElement
  if (isPasteIntoToolbarDialog) {
    log.debug('Paste event occurred in toolbar dialog, ignoring')
    return
  }

  const clipboardItems = [...(event.clipboardData?.items || [])]
  const clipboardItemTypes = clipboardItems.map((item) => typeof item?.type === 'string' ? item.type : '')
  if (log.isDebugEnabled()) {
    log.debug(`Paste event contains ${clipboardItems.length} items with types: ${clipboardItemTypes.join(', ')}`)
  }
  const hasImage = clipboardItemTypes.some((type) => type.startsWith('image/'))
  if (hasImage) {
    log.debug('Paste event contains image, ignoring')
    return
  }

  const plainText = normalizeLineEndings(event.clipboardData?.getData('text/plain') || '')
  if (log.isDebugEnabled()) {
    log.debug(`Paste event contains plain text: ${plainText}`)
  }
  event.preventDefault()
  event.stopPropagation()

  if (plainText) {
    insertText(plainText)
  }
}

onMounted(() => {
  if (props.allowAttachments) {
    const openFilePicker = () => fileInputRef.value.click()
    toastuiEditor.value.invoke('addCommand', 'wysiwyg', 'attachFile', openFilePicker)
    toastuiEditor.value.invoke('addCommand', 'markdown', 'attachFile', openFilePicker)
  }
})
function onLoad() {
  markdownAccessibilityFixes.fixAccessibilityIssues(idForToastUIEditor, props.allowInsertImages)

  const injectFooterLink = (retries = 0, maxRetries = 100) => {
    if (toastuiEditor.value) {
      // Check for standard mode switch container class name variants
      const footerContainer = toastuiEditor.value.$el.querySelector('.toastui-editor-mode-switch') || toastuiEditor.value.$el.querySelector('.toastui-editor-md-mode-switch')

      // If the element exists and our Vue ref is ready, prepend it
      if (footerContainer && editorFeatureLinkRef.value) {
        footerContainer.prepend(editorFeatureLinkRef.value);
        return;
      }

      // Stop trying if we hit our maximum attempts limit (e.g., 100 retries * 100ms = 10 seconds)
      if (retries >= maxRetries) {
        console.warn('TOAST UI Editor footer container did not appear in time.');
        return;
      }
    }

    // Re-check again after a short delay
    setTimeout(() => {
      injectFooterLink(retries + 1, maxRetries);
    }, 100);
  };

  // Kick off the checking loop
  injectFooterLink();
}

const updateValue = () => {
  value.value = fetchValue()
}
const fetchValue = () => {
  if (props.useHtml) {
    return htmlText()
  }
  return markdownText()
}
const imgMatch = /^\!\[.*\]\(.*\)/

const handleOnChange = () => {
  attachmentError.value = ''

  const startTime = performance.now();
  updateValue()
  const endTime = performance.now();
  const totalMs = endTime - startTime;

  // This looks for an image at the start of the description and adds a newline before it
  const maxLenToConsiderInsertingNewLine = 100000
  if (value.value && value.value.length < maxLenToConsiderInsertingNewLine && value.value.match(imgMatch)) {
    moveCursorToStart()
    insertText('\n')
    moveCursorToStart()
    updateValue()
  }

  const minLenToConsiderDebounce = 10000
  if (value.value?.length < minLenToConsiderDebounce) {
    if (onChangeFunc.value !== withoutDebounce) {
      log.info(`Message is too small, change handleOnChange back to default - no debounce`)
      onChangeFunc.value = withoutDebounce
    }
  } else if ( value.value?.length > minLenToConsiderDebounce) {
    const functionCandidate = debounceBasedOnRetrievingTextLatency(totalMs)
    if (functionCandidate.func !== onChangeFunc.value) {
      log.info(`Change handleOnChange function to ${functionCandidate.message}`)
      onChangeFunc.value = functionCandidate.func
    }
  }
  emit('value-changed', value.value)
}
const debounceBasedOnRetrievingTextLatency = (latencyInMs) => {
  if (latencyInMs < 10) {
    return { func: withoutDebounce, message: 'no debounce' }
  } else if (latencyInMs < 30) {
    return { func: debounce200, message: '200ms debounce' }
  } else if (latencyInMs < 50) {
    return { func: debounce400, message: '400ms debounce' }
  } else if (latencyInMs < 80) {
    return { func: debounce600, message: '600ms debounce' }
  } else if (latencyInMs < 120) {
    return { func: debounce800, message: '800ms debounce' }
  }
  return { func: debounce1000, message: '1s debounce' }
}
const withoutDebounce = handleOnChange
const debounce200 = useDebounceFn(handleOnChange, 200)
const debounce400 = useDebounceFn(handleOnChange, 400)
const debounce600 = useDebounceFn(handleOnChange, 600)
const debounce800 = useDebounceFn(handleOnChange, 800)
const debounce1000 = useDebounceFn(handleOnChange, 1000)
const onChangeFunc = ref(withoutDebounce)

const editorFeatureLinkRef = ref(null)
function onKeydown(mode, event) {
  const eventType = event.key.toUpperCase()
  if (eventType === 'TAB' || eventType === 'ESCAPE') {
    if (!event.shiftKey) {
      event.stopPropagation()
      editorFeatureLinkRef?.value?.focus({ focusVisible: true })
    }
  } else if (event.ctrlKey && event.altKey && !event.shiftKey) {
    if (event.key === 't') {
      markdownAccessibilityFixes.clickOnHeaderToolbarButton(idForToastUIEditor)
    } else if (event.key === 's') {
      markdownAccessibilityFixes.clickOnFontSizeToolbarButton(idForToastUIEditor)
    } else if (event.key === 'i') {
      markdownAccessibilityFixes.clickOnImageToolbarButton(idForToastUIEditor)
    } else if (event.key === 'r') {
      markdownAccessibilityFixes.clickOnLinkToolbarButton(idForToastUIEditor)
    } else if (event.key === 'a') {
      markdownAccessibilityFixes.clickOnAttachmentToolbarButton(idForToastUIEditor)
    } else if (event.key === 'w') {
      event.preventDefault()
      event.stopPropagation()
      showInsertTableDialog.value = true
    }
  }
}

function handleFocus() {
  if (props.label) {
    announcer.polite(props.label)
  }
}
const descriptionWarningMsg = computed(() => {
  return substituteCommunityValue(appConfig?.descriptionWarningMessage, 'descriptionWarningMessage')
})
const communityValue = computed(() => {
  let res = appConfig.defaultCommunityDescriptor
  if (props.allowCommunityElevation) {
    if (props.userCommunity) {
      res = props.userCommunity
    } else {
      if (route.params.projectId) {
        if (skillsDisplayInfo.isSkillsDisplayPath()) {
          res = skillDisplayAttributes.projectUserCommunityDescriptor
        } else {
          res = projConfig.getProjectCommunityValue();
        }
      } else if (route.params.quizId) {
        res = quizConfig.quizCommunityValue;
      }
    }
  }
  return res
})
const allowedAttachmentFileTypes = appConfig.allowedAttachmentFileTypes
const maxAttachmentSize = appConfig.maxAttachmentSize
const substituteCommunityValue = (warningMsg, configName) => {
  let errMsg = ''
  if (props.allowCommunityElevation && !props.userCommunity) {
    if (route.params.projectId) {
      errMsg = `projId=[${route.params.projectId}] `
    } else if (route.params.quizId) {
      errMsg = `quizId=[${route.params.quizId}] `
    }
  }
  try {
    return projectCommunityReplacement.populateProjectCommunity(warningMsg, communityValue.value, `${errMsg} config.${configName}`);
  } catch(err) {
    console.error(err)
    // eslint-disable-next-line vue/no-side-effects-in-computed-properties
    router.push({ name: 'ErrorPage', query: { err } });
  }

  return communityValue
}
const attachmentWarningMessage = computed(() => {
  return substituteCommunityValue(appConfig?.attachmentWarningMessage, 'attachmentWarningMessage')
});

const allowedAttachmentMimeTypes = appConfig.allowedAttachmentMimeTypes

const hasNewAttachment = ref(false)
const byteFormat = useByteFormat()
let activeAttachmentUploads = 0
function attachFile(event) {
  if (!props.allowAttachments || props.disabled) {
    return
  }
  const files = event?.dataTransfer?.files ? event?.dataTransfer?.files : event?.target?.files
  if (files && files.length > 0) {
    const file = [...files].find((el) => allowedAttachmentMimeTypes.some((type) => el.type.indexOf(type) !== -1))
    event.preventDefault()
    event.stopPropagation()
    if (file) {
      hasNewAttachment.value = true
      attachmentError.value = '' // reset any previous error
      if (file.size <= maxAttachmentSize) {
        const data = new FormData()
        data.append('file', file)
        activeAttachmentUploads += 1
        if (activeAttachmentUploads === 1) {
          emit('attachment-uploading', true)
        }
        FileUploadService.upload(props.uploadUrl, data, (response) => {
          if (toastuiEditor.value) {
            addFileLink(response.data.href, response.data.filename)
            // Publish the link before allowing the parent to submit, even if editor changes are debounced.
            if (value.value !== fetchValue()) {
              handleOnChange()
            }
          }
          if (fileInputRef.value) {
            fileInputRef.value.value = ''
          }
        }, (err) => {
          const explanation = err?.response?.data?.explanation
          if (explanation) {
            attachmentError.value = `Error uploading file [${file.name}] - ${err?.response?.data?.explanation}`
          } else {
            attachmentError.value = `Error uploading file [${file.name}] - ${err?.message}`
          }
        }).finally(() => {
          activeAttachmentUploads -= 1
          if (activeAttachmentUploads === 0) {
            emit('attachment-uploading', false)
          }
        })
      } else {
        attachmentError.value = `Unable to upload attachment - File size [${byteFormat.prettyBytes(file.size)}] exceeds maximum file size [${byteFormat.prettyBytes(maxAttachmentSize)}]`
      }
    } else {
      attachmentError.value = `Unable to upload attachment - File type is not supported. Supported file types are [${allowedAttachmentFileTypes}]`
    }
  }
}
const editorStyle = computed(() => {
  if (!props.resizable) {
    return {}
  }
  return {
    resize: 'vertical',
    overflow: 'auto',
    'min-height': '285px'
  }
})
const showGenerateDescriptionDialog = ref(false)
const updateDescription = (newDesc) => {
  callSetMarkdownText(newDesc)
}

const generateDescriptionDialogRef = ref(null)
const onDialogShow = () => {
  const newValue = fetchValue()
  generateDescriptionDialogRef.value.updateDescription(newValue)
}
const validationService = useDescriptionValidatorService()
const prefixInvalidParagraphs = (value, prefix) => {
  if (props.prefixInvalidParagraphs) {
    return props.prefixInvalidParagraphs(value, prefix)
  }
  const enabledIdParams = !props.requestCommunityElevation ? props.allowCommunityElevation : false
  return validationService.addPrefixToInvalidParagraphs(value, prefix, enabledIdParams, props.requestCommunityElevation, enabledIdParams)
}
const addPrefixToInvalidParagraphs = (prefixInfo) => {
  return prefixInvalidParagraphs(markdownText(), prefixInfo.prefix).then((result) => {
    updateDescription(result.newDescription)
  })
}

const valueWithMissingPrefix = ref('')
const previewingMissing = computed(() => valueWithMissingPrefix.value && valueWithMissingPrefix.value.length > 0)
const showAiButton = computed(() => !props.disableAiPrompt && appConfig.enableOpenAIIntegration && !previewingMissing.value)
const loadingMissingPreview = ref(false)
const showWherePrefixWouldBeAdded = (prefixInfo) => {
  loadingMissingPreview.value = true
  const originalValue = markdownText()
  const missingPrefix = 'mmmmmissinggggg'
  return prefixInvalidParagraphs(originalValue, missingPrefix).then((result) => {
    valueWithMissingPrefix.value = result.newDescription.replaceAll(missingPrefix, `<span class="p-1 border border-red-500 rounded">${prefixInfo.prefix}</span>`)
  }).finally(() => {
    loadingMissingPreview.value = false
  })
}
const closeMissingPrefixView = () => {
  valueWithMissingPrefix.value = ''
}
const setMarkdownText = (newText) => {
  callSetMarkdownText(newText)
  updateValue()
}
defineExpose({
  setMarkdownText,
})
</script>

<template>
  <div id="markdown-editor" @drop="attachFile" class="flex flex-col gap-2 text-left" :data-cy="`${name}MarkdownEditor`">
    <div class="flex">
      <div class="flex-1">
        <label v-if="showLabel"
               data-cy="markdownEditorLabel"
               :class="`${labelClass}`"
               :for="name" @click="focusOnMarkdownEditor">{{ label }}:</label>
      </div>
      <SkillsButton v-if="showAiButton"
                    icon="fa-solid fa-wand-magic-sparkles"
                    :label="appConfig.aiLabel"
                    size="small"
                    data-cy="aiButton"
                    @click="showGenerateDescriptionDialog = true"/>
    </div>
    <insert-table-dialog
      v-model="showInsertTableDialog"
      @insert-table="insertTable" />
    <generate-description-dialog1
        v-if="showGenerateDescriptionDialog"
        ref="generateDescriptionDialogRef"
        v-model="showGenerateDescriptionDialog"
        :type="aiPromptType"
        :community-value="communityValue"
        @generated-desc="updateDescription"
        @show="onDialogShow" />
    <BlockUI :blocked="disabled">


      <div v-if="descriptionWarningMsg"
           data-cy="descriptionWarningMessage"
           class="border border-surface bg-sky-50 text-blue-800 dark:bg-surface-800 dark:text-yellow-50 rounded-t px-3 py-2 sd-theme-tile-background flex gap-2 items-center"
      >
        <i class="fa-solid fa-circle-exclamation text-lg" aria-hidden="true"></i> {{ descriptionWarningMsg }}
      </div>

      <Card v-if="previewingMissing">
        <template #content>
          <div class="w-full flex justify-end sticky top-2 right-2 !z-10">
            <SkillsButton  icon="fa-solid fa-x"
                          label="Close Missing Preview"
                          size="small"
                          severity="warn"
                          :outlined="false"
                          data-cy="closeMissingPreviewBtn"
                          @click="closeMissingPrefixView"/>
          </div>
          <MarkdownText :text="valueWithMissingPrefix"
                        data-cy="missingPreviewText"
                        :instance-id="`${idForToastUIEditor}-missing`"/>
        </template>
      </Card>
      <toast-ui-editor v-show="!previewingMissing"
                       :id="idForToastUIEditor"
                       :style="editorStyle"
                       :class="{'editor-theme-dark' : themeHelper.isDarkTheme, 'is-resizable': resizable, 'no-top-border' : descriptionWarningMsg }"
                       data-cy="markdownEditorInput"
                       ref="toastuiEditor"
                       initialEditType="wysiwyg"
                       previewStyle="tab"
                       :initialValue="value"
                       :options="editorOptions"
                       :height="markdownHeight"
                       :disabled="disabled"
                       @paste.capture="handlePasteAsText"
                       @change="onChangeFunc"
                       @keydown="onKeydown"
                       @focus="handleFocus"
                       @load="onLoad" />

      <a v-if="!previewingMissing"
         data-cy="editorFeaturesUrl"
         ref="editorFeatureLinkRef"
         aria-label="SkillTree documentation of rich text editor features"
         :href="`${appConfig.docsHost}/dashboard/user-guide/rich-text-editor.html`"
         class="editor-footer-link text-gray-700"
         target="_blank">
        <i class="far fa-question-circle editor-help-footer-help-icon"/>
      </a>

      <Message
          v-if="attachmentWarningMessage && hasNewAttachment"
          severity="error"
          data-cy="attachmentWarningMessage"
          class="m-0 mt-2">
        {{ attachmentWarningMessage }}
      </Message>
    </BlockUI>
    <div v-show="!previewingMissing" class="flex gap-2">
      <Message severity="error"
             variant="simple"
             size="small"
             :closable="false"
             data-cy="descriptionError"
             :id="`${name}Error`">{{ errorMessage || '' }}</Message>
      <prefix-controls v-if="errorMessage"
                       :id="`${id}PrefixControls`"
                       :is-loading="loadingMissingPreview"
                       :show-preview-control="true"
                       :community-value="communityValue"
                       @preview-prefix="showWherePrefixWouldBeAdded"
                       @add-prefix="addPrefixToInvalidParagraphs" />
    </div>

    <input @change="attachFile"
           type="file"
           ref="fileInputRef"
           aria-label="ability to attach a file"
           aria-errormessage="attachmentError"
           :accept="allowedAttachmentFileTypes"
           hidden />
    <Message severity="error" v-if="attachmentError"
             class="m-0 mt-2"
             @close="attachmentError = ''"
             role="alert"
             data-cy="attachmentError"
             id="attachmentError">{{ attachmentError }}
    </Message>
  </div>
</template>

<style scoped>

.editor-help-footer-help-icon {
  font-size: 1rem;
}

</style>

<style>
.is-resizable > div {
  height: 100% !important;
  min-height: 238px !important;
}

.is-resizable .toastui-editor-defaultUI > .toastui-editor-main,
.is-resizable .toastui-editor-defaultUI > .toastui-editor-main > .toastui-editor-main-container,
.is-resizable .toastui-editor-defaultUI > .toastui-editor-main > .toastui-editor-main-container > .toastui-editor-ww-container > .toastui-editor {
  min-height: 238px !important;
}

.editor-theme-dark .toastui-editor-ww-container,
.editor-theme-dark .toastui-editor-md-container,
.editor-theme-dark .toastui-editor-popup-body {
  background-color: #1f2937 !important;
}
.editor-theme-dark .toastui-editor-defaultUI-toolbar,
.editor-theme-dark .toastui-editor-md-tab-container,
.editor-theme-dark .toastui-editor-ww-code-block pre,
.editor-theme-dark .toastui-editor-contents code,
.editor-theme-dark .toastui-editor-md-code-block-line-background {
  background-color: #374151 !important;
}

.editor-theme-dark .toastui-editor-popup-body li:hover {
  background-color: #41444a !important;
  color: #dadde6 !important;
}

.editor-theme-dark .toastui-editor-popup-body input,
.editor-theme-dark .toastui-editor-popup-add-image .toastui-editor-file-name.has-file {
  color: #dadde6 !important;
}

.editor-theme-dark .toastui-editor-contents p,
.editor-theme-dark .toastui-editor-contents hr,
.editor-theme-dark .toastui-editor-popup-add-image .toastui-editor-tabs .tab-item,
.editor-theme-dark .toastui-editor-popup-body label,
.editor-theme-dark .toastui-editor-ww-code-block pre,
.editor-theme-dark .toastui-editor-contents code,
.editor-theme-dark .toastui-editor-contents h1,
.editor-theme-dark .toastui-editor-contents h2,
.editor-theme-dark .toastui-editor-contents h3,
.editor-theme-dark .toastui-editor-contents h4,
.editor-theme-dark .toastui-editor-contents h5,
.editor-theme-dark .toastui-editor-contents h6,
.editor-theme-dark .ProseMirror div,
.editor-theme-dark .toastui-editor-md-marked-text,
.editor-theme-dark .toastui-editor-md-table-cell{
  color: rgba(255, 255, 255, 0.87) !important;
}

.editor-theme-dark .toastui-editor-toolbar-group button {
  background-color: #c2ccda !important;
  color: #454545 !important;
}
.editor-theme-dark span.placeholder.ProseMirror-widget {
  color: #d5d5d5 !important;
}

.editor-theme-dark .toastui-editor-toolbar-icons {
  color: #c2ccda !important;
}
.editor-theme-dark .toastui-editor-defaultUI {
  border: 1px solid #424b57
}

.no-top-border .toastui-editor-defaultUI {
  border-top: none !important;
  border-top-left-radius: 0 !important;
  border-top-right-radius: 0 !important;
}

div.toastui-editor-ww-code-block:after {
  content: none !important;
}

.attachment-button {
  font-size: 1.1rem !important;
  color: #6c6c6c !important;
  background-image: none !important;
}

span.placeholder.ProseMirror-widget {
  color: #687278 !important;
}

div.toastui-editor-contents {
  font-size: 0.9rem !important;
}
.toastui-editor-defaultUI-toolbar {
  flex-wrap: wrap;
}

.toastui-editor .toastui-editor-contents  blockquote p {
  color: #636363;
}

/* Flex rules to push the link to the left and keep the layout neat */
.toastui-editor-mode-switch {
  display: flex !important;
  justify-content: flex-end;
  align-items: center;
}

.editor-footer-link {
  margin-right: auto;
  margin-top: 5px;
  margin-left: 10px;
  display: inline-flex;
  align-items: center;
  text-decoration: none;
}
.editor-theme-dark .editor-footer-link {
  color: #c2ccda !important;
}


.toastui-editor-mode-switch .tab-item {
  color: #606060 !important;
}
.toastui-editor-mode-switch .tab-item.active {
  color: #000000 !important;
}

.editor-theme-dark .toastui-editor-mode-switch {
  background-color: #1f2937 !important;
}

.toastui-editor-mode-switch {
  padding-bottom: 5px !important;;
}


.toastui-editor-mode-switch .tab-item.active {
  font-width: bold;
}

.editor-theme-dark .toastui-editor-mode-switch .tab-item {
  background-color: #374151 !important;
  color: #c2ccda !important;
}
.editor-theme-dark .toastui-editor-mode-switch .tab-item.active {
  background-color: #1f2937 !important;
  color: #ffffff !important;
  border-top: none !important;
}

.toastui-editor-toolbar {
  height: 45px !important;
}

.toastui-editor-toolbar .toastui-editor-md-tab-container .tab-item {
  height: 32px !important;
}

.toastui-editor-defaultUI-toolbar button[disabled="true"] {
  opacity: 0.3 !important;;
}


/* .toastui-editor-md-tab-container is the container for tabs in the markdown mode */
.toastui-editor-md-tab-container .tab-item.active {
  font-weight: bold;
}

.toastui-editor-md-tab-container .tab-item:not(.active) {
  color: #686868 !important;
}

.editor-theme-dark .toastui-editor-md-tab-container .tab-item {
  background-color: #374151 !important;
  color: #c2ccda !important;
}

.editor-theme-dark .toastui-editor-md-tab-container .tab-item.active {
  color: #ffffff !important;
  background-color: #1f2937 !important;
  border-bottom: none !important;
}

</style>
