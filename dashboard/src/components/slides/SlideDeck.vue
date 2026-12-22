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
<script setup lang="ts">
import {ref, onMounted, watch, computed, shallowRef, onUnmounted, isReadonly, useTemplateRef} from 'vue';
import axios from 'axios';
import { useFullscreen } from '@vueuse/core'
import * as pdfjsLib from 'pdfjs-dist';
import type { PDFDocumentProxy } from 'pdfjs-dist';
import pdfWorker from 'pdfjs-dist/build/pdf.worker.min.mjs?url';
import 'pdfjs-dist/web/pdf_viewer.css';
import { EventBus, LinkTarget, PDFLinkService } from 'pdfjs-dist/web/pdf_viewer.mjs';
import {useDebounceFn} from '@vueuse/core'
import {useSkillsAnnouncer} from "@/common-components/utilities/UseSkillsAnnouncer.js";
import PrevNextBtns from "@/components/slides/PrevNextBtns.vue";
import { useExportUtil } from '@/components/utils/UseExportUtil.js';
import { useResizeSupport } from '@/components/slides/UseResizeSupport.js';
import SkillsClientPath from '@/router/SkillsClientPath.js';

const props = defineProps({
  slidesId: {
    type: String,
    required: true
  },
  pdfUrl: {
    type: String,
    required: true
  },
  defaultWidth: {
    type: Number,
    required: false,
  },
  maxWidth: {
    type: Number,
    required: false,
  },
  ableToResize: {
    type: Boolean,
    required: false,
    default: true
  }
});
const emit = defineEmits(['on-resize'])

pdfjsLib.GlobalWorkerOptions.workerSrc = pdfWorker;

const announcer = useSkillsAnnouncer()

const isInitLoading = ref(true);
const isRendingPage = ref(false);
const pdfDoc = shallowRef<PDFDocumentProxy | null>(null);
const currentPage = ref(1)
const annotationLayerRef = ref<HTMLDivElement | null>(null)
const linkService = new PDFLinkService({
  eventBus: new EventBus(),
  externalLinkTarget: LinkTarget.BLANK,
  externalLinkRel: 'noopener noreferrer',
  ignoreDestinationZoom: true,
})
// Adapt PDF.js destination navigation to our single-page slide viewer.
linkService.setViewer({
  get currentPageNumber() { return currentPage.value },
  set currentPageNumber(pageNum) { renderPage(pageNum) },
  pagesRotation: 0,
  isInPresentationMode: false,
  scrollPageIntoView: ({ pageNumber }) => renderPage(pageNumber),
  nextPage: () => nextPage(),
  previousPage: () => prevPage(),
  pageLabelToPageNumber: () => null,
})

const width = ref(0)
const height = ref(0)

const containerRef = ref(null);
const { isFullscreen, enter, exit, toggle } = useFullscreen(containerRef)


const resizeSupport = useResizeSupport()
watch(isFullscreen, (newValue) => {
  renderPage(currentPage.value).then(() => {
    if (newValue) {
      showFullScreenMsg.value = true
      setTimeout(() => {
        showFullScreenMsg.value = false
      }, 3000)
      resizeSupport.removeResizeSupport()
    } else {
      if (props.ableToResize) {
        createResizeSupport()
      }
    }
  })
})

onMounted(() => {
  loadPdf().then(() => {
    if (props.ableToResize) {
      createResizeSupport()
    }
  })
  document.addEventListener('keydown', handleKeyDown);
});

onUnmounted(() => {
  document.removeEventListener('keydown', handleKeyDown);
});

const handleKeyDown = (e) => {
  if (!isFullscreen.value) return;
  if (['Enter', ' '].includes(e.key) && e.target instanceof Element &&
      e.target.closest('a, button, input, select, textarea, [contenteditable="true"]')) return;

  switch (e.key) {
    case 'ArrowRight':
    case ' ':
    case 'Enter':
      e.preventDefault();
      nextPage();
      break;
    case 'ArrowLeft':
    case 'Backspace':
      e.preventDefault();
      prevPage();
      break;
    case 'Escape':
      if (document.fullscreenElement) {
        document.exitFullscreen();
      }
      break;
  }
};

const loadPdf = async () => {
  const documentUrl = new URL(props.pdfUrl, window.location.href);
  const isEmbeddedAttachment = SkillsClientPath.isSkillsClientIframePath() &&
      documentUrl.origin === window.location.origin && !documentUrl.username && !documentUrl.password &&
      documentUrl.pathname.startsWith('/api/download/');
  // PDF.js fetches URLs outside Axios, so embedded attachments must use the display's authenticated client.
  const source = isEmbeddedAttachment
      ? { data: (await axios.get<ArrayBuffer>(documentUrl.href, { responseType: 'arraybuffer' })).data }
      : { url: documentUrl.href };
  const loadingTask = pdfjsLib.getDocument({ ...source, docBaseUrl: documentUrl.href });
  return loadingTask.promise.then((pdf) => {
    pdfDoc.value = pdf;
    linkService.setDocument(pdf);
    return renderPage(currentPage.value).then(() => {
      isInitLoading.value = false;
    })
  })
}

const renderAfterWidthChange = useDebounceFn(() => {
  // The slide or fullscreen state may have changed while this render was pending.
  if (!isFullscreen.value) {
    renderPage(currentPage.value)
  }
}, 350)

watch(() => props.maxWidth, () => {
  if (!isInitLoading.value && !isFullscreen.value) {
    renderAfterWidthChange()
  }
})

const renderPage = (pageNum, requestedWidth = null, announce = true) => {
  if (isRendingPage.value || pageNum < 1 || pageNum > totalPages.value) {
    return Promise.resolve();
  }
  isRendingPage.value = true;
  const pdfDocLocal = pdfDoc.value;
  if (!pdfDocLocal) {
    isRendingPage.value = false;
    return Promise.resolve();
  }
  return pdfDocLocal.getPage(pageNum).then((page) => {
    const scale = 1;
    let viewport = page.getViewport({scale: scale,});
    if (isFullscreen.value) {
      const newScale = Math.min(window.innerWidth / viewport.width, window.innerHeight / viewport.height);
      viewport = page.getViewport({scale: newScale,});
    } else if (requestedWidth != null) {
      const newScale = requestedWidth / viewport.width;
      viewport = page.getViewport({scale: newScale,});
    } else if (props.maxWidth && props.maxWidth < viewport.width) {
      const newScale = props.maxWidth / viewport.width;
      viewport = page.getViewport({scale: newScale,});
    } else if (props.defaultWidth != null) {
      const widthToUse = Math.min(props.defaultWidth, props.maxWidth || Number.MAX_SAFE_INTEGER)
      const newScale = widthToUse / viewport.width;
      viewport = page.getViewport({scale: newScale,});
    }

    // Support HiDPI-screens.
    let outputScale = window.devicePixelRatio || 1;

    const canvas = document.getElementById('pdfCanvasId');
    if (!(canvas instanceof HTMLCanvasElement)) return;
    const context = canvas.getContext('2d');
    if (!context) return;

    canvas.width = Math.floor(viewport.width * outputScale);
    canvas.height = Math.floor(viewport.height * outputScale);
    canvas.style.width = Math.floor(viewport.width) + "px";
    canvas.style.height = Math.floor(viewport.height) + "px";

    width.value = viewport.width
    height.value = viewport.height
    const annotationLayerDiv = annotationLayerRef.value
    if (!annotationLayerDiv) return
    annotationLayerDiv.replaceChildren()
    annotationLayerDiv.style.setProperty('--total-scale-factor', String(viewport.scale * viewport.userUnit))

    const transform = outputScale !== 1
        ? [outputScale, 0, 0, outputScale, 0, 0]
        : null;

    const renderContext = {
      canvasContext: context,
      transform: transform,
      viewport: viewport
    };

    return page.render(renderContext).promise.then(function () {
      return page.getTextContent();
    }).then(function (textContent) {
      // const textLayerDiv = document.getElementById("text-layer")
      const textLayerDiv = document.getElementById("text-layer")

      // Clear previous text layer content
      textLayerDiv.innerHTML = '';

      const textLayer = new pdfjsLib.TextLayer({
        textContentSource: textContent,
        viewport: viewport,
        container: textLayerDiv,
      });

      return textLayer.render().then(async () => {
        const annotations = await page.getAnnotations({ intent: 'display' })
        const annotationLayer = new pdfjsLib.AnnotationLayer({
          div: annotationLayerDiv,
          page,
          viewport: viewport.clone({ dontFlip: true }),
          linkService,
          accessibilityManager: null,
          annotationCanvasMap: null,
          annotationEditorUIManager: null,
          structTreeLayer: null,
          commentManager: null,
          annotationStorage: pdfDocLocal.annotationStorage,
        })
        await annotationLayer.render({
          div: annotationLayerDiv,
          page,
          viewport: viewport.clone({ dontFlip: true }),
          linkService,
          // Only expose actions supported by this single-page viewer. In particular,
          // SetOCGState needs optional-content rendering that our adapter does not provide.
          annotations: annotations.filter((annotation) =>
              annotation.annotationType === pdfjsLib.AnnotationType.LINK &&
              (annotation.url || annotation.dest ||
                  ['NextPage', 'PrevPage', 'FirstPage', 'LastPage'].includes(annotation.action))),
          renderForms: false,
          enableScripting: false,
        })
        currentPage.value = pageNum
        isRendingPage.value = false
        linkService.eventBus.dispatch('textlayerrendered', {
          pageNumber: pageNum,
          source: { textLayer: { div: textLayerDiv } },
        })
        page.cleanup();
        if (announce) {
          announcer.polite(`Rendered pdf page ${pageNum} of ${pdfDocLocal.numPages}`)
        }
      })
    });
  }).finally(() => {
    isRendingPage.value = false
  })
}

const totalPages = computed(() => pdfDoc.value?.numPages || 0)

const prevPage = () => {
  if (!isRendingPage.value) {
    renderPage(currentPage.value - 1)
  }
}
const nextPage = () => {
  if (!isRendingPage.value) {
    renderPage(currentPage.value + 1)
  }
}

const createResizeSupport = () => {
  resizeSupport.initResizeSupport(
      `#${props.slidesId}Container`,
      `#${props.slidesId}ResizeHandle`,
      (latestWidth) => {
        renderPage(currentPage.value, latestWidth)
      }, (latestWidth) => {
        emit('on-resize', latestWidth)
      }
  )
}

const resizeBigger = () => {
  const newWidth = width.value + 10
  renderPage(currentPage.value, newWidth, false).then(() => {
    announcer.assertive(`Resized the slides to ${newWidth} width`)
  })
  emit('on-resize', newWidth)
}
const resizeSmaller = () => {
  const newWidth = width.value - 10
  renderPage(currentPage.value, newWidth, false).then(() => {
    announcer.assertive(`Resized the slides to ${newWidth} width`)
  })
  emit('on-resize', newWidth)

}

const slidesContainerStyle = computed(() => {
  if (!isFullscreen.value) {
    return {
      height: `${height.value + 5}px`,
      width: `${width.value + 5}px`,
    }
  }
  return {}
})

const showFullScreenMsg = ref(false)
const isLastSlideInFullscreen = computed(() => {
  return isFullscreen.value && currentPage.value === totalPages.value
})


const exportUtil = useExportUtil()
const downloadPdf = () => {
  exportUtil.ajaxDownload(`${props.pdfUrl}?alwaysReturnContentDispositionForPdf=true`)
}
</script>

<template>
  <div>
    <div>
      <skills-spinner :is-loading="isInitLoading" v-if="isInitLoading"/>
      <div class="flex justify-center">
        <div class="flex flex-col">
          <div
              class="flex justify-end p-2 bg-surface-100 dark:bg-surface-700 border-l-1 border-r-1 border-t-1 rounded-t gap-2">
            <SkillsButton
                icon="fa-solid fa-expand"
                size="small"
                v-if="!isFullscreen && !isInitLoading"
                :id="`${slidesId}FullscreenBtn`"
                class="shadow-md"
                aria-label="Enter fullscreen mode for slides"
                data-cy="slidesFullscreenBtn"
                @click="enter"
            />
          </div>
          <div ref="containerRef" :id="`${slidesId}Container`"
               data-cy="slidesViewport"
               :aria-busy="isInitLoading || isRendingPage"
               class="border-r-1 border-l-1 relative hover-resize-container"
               :class="{'presentation-mode bg-surface-700 w-screen h-screen': isFullscreen}"
               :style="slidesContainerStyle">
            <canvas id="pdfCanvasId" class="z-0 absolute top-0 left-0"></canvas>
            <div id="text-layer" tabindex="-1" class="textLayer absolute top-0 left-0 w-full h-full z-40"
                 style="--total-scale-factor: 1"></div>
            <div ref="annotationLayerRef" data-cy="slidesAnnotationLayer"
                  class="annotationLayer absolute top-0 left-0 z-40 overflow-hidden"
                 style="--scale-round-x: 1px; --scale-round-y: 1px"></div>

            <button
                v-if="!isFullscreen && ableToResize"
                :id="`${slidesId}ResizeHandle`"
                data-cy="slidesResizeHandle"
                class="resize-handle absolute bottom-2 right-2 px-1 rounded shadow-md z-50 bg-surface-100 dark:bg-surface-700 text-primary cursor-ew-resize hover:bg-surface-200 dark:hover:bg-surface-600"
                aria-label="Resize slides dimensions. Press right or left to resize."
                @keyup.right="resizeBigger"
                @keyup.left="resizeSmaller"
            >
              <i class="fas fa-expand-alt fa-rotate-90"></i>
            </button>

            <div v-if="isFullscreen"
                 :class="{ 'only-on-hover': !showFullScreenMsg && !isLastSlideInFullscreen }"
                  class="fixed bottom-4 left-1/2 transform -translate-x-1/2 z-50">
              <Message data-cy="slidesFullscreenMsg" :closable="false">
                <div class="flex flex-col gap-2 min-w-[40rem] text-center">
                  <div v-if="!isLastSlideInFullscreen">Use left/right arrow keys to navigate between slides and <Tag>Esc</Tag>to exit or use the</div>
                  <div v-else>You've reach the last slide press <Tag>Esc</Tag> to exit</div>

                  <div class="flex justify-center align-center gap-2">
                    <div class="w-1/4"></div>
                    <div class="flex justify-center flex-1">
                      <prev-next-btns
                          :current-page="currentPage"
                          :total-pages="totalPages"
                          @prev-page="prevPage"
                          @next-page="nextPage"/>
                    </div>
                    <div class="w-1/4 flex justify-end">
                      <SkillsButton label="Exit"
                                    @click="exit"
                                    data-cy="slidesExitFullscreenBtn"
                                    icon="fa-solid fa-minimize"
                                    aria-label="Exit fullscreen mode"
                                    size="small"/>
                    </div>

                  </div>
                </div>
              </Message>
            </div>

          </div>
          <div v-if="!isInitLoading && !isFullscreen"
               class="flex items-center justify-between bg-surface-100 dark:bg-surface-700 border-l-1 border-r-1 border-b-1 rounded-b p-2">
            <div class="flex-1"></div> <!-- Spacer for left side -->
              <prev-next-btns
                  :current-page="currentPage"
                  :total-pages="totalPages"
                  @prev-page="prevPage"
                  @next-page="nextPage" />
            <div class="flex-1 flex justify-end">
              <SkillsButton
                  aria-label="Download PDF"
                  icon="fa-solid fa-download"
                  @click="downloadPdf"
                  data-cy="slidesDownloadPdfBtn"
                  class="shadow-md"
                  size="small"/>
            </div>
          </div>
        </div>
      </div>


    </div>
  </div>
</template>

<style scoped>

.only-on-hover {
  opacity: 0;
}
.only-on-hover:hover {
  opacity: 1;
}

.resize-handle {
  opacity: 0;
  transition: opacity 0.2s ease-in-out;
}

.hover-resize-container:hover .resize-handle {
  opacity: 1;
}
.resize-handle:focus {
  opacity: 1;
}

.presentation-mode {
  max-width: 100vw;
  max-height: 100vh;
  display: flex;
  justify-content: center;
  align-items: center;
}

.presentation-mode #pdfCanvasId {
  max-width: 100%;
  max-height: 100vh;
  object-fit: contain;
}
</style>
