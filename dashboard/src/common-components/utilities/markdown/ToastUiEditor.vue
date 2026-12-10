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
<script>
const editorEvents = [
  'load',
  'change',
  'focus',
  'keydown',
];
// also available events: 'blur', 'keyup', 'beforeConvertWysiwygToMarkdown', 'beforePreviewRender', 'caretChange',
</script>
<script setup>
import Editor from '@toast-ui/editor';
import { onMounted } from 'vue';

// Match the comments that Toast UI can already convert to its WYSIWYG comment node.
const toastUiHtmlComment = /<! ---->|<!--(?:-?[^>-])(?:-?[^-])*-->/;

const isNonEmptyParagraph = (node) => node?.type.name === 'paragraph' && node.childCount > 0;

const preserveHtmlParagraphBreaks = (editor) => {
  const convertors = editor.convertor.toWwConvertors;
  const convertHtmlBlock = convertors.htmlBlock;
  // Toast UI uses an empty paragraph to represent a Markdown paragraph break, but
  // its HTML block converter doesn't insert one between adjacent paragraphs.
  convertors.htmlBlock = (state, node) => {
    const blocks = state.top().content;
    const firstHtmlBlock = blocks.length;
    convertHtmlBlock(state, node);

    const paragraph = state.schema.nodes.paragraph;
    for (let index = blocks.length - 1; index >= Math.max(firstHtmlBlock, 1); index--) {
      if (isNonEmptyParagraph(blocks[index - 1]) && isNonEmptyParagraph(blocks[index])) {
        blocks.splice(index, 0, paragraph.create());
      }
    }
    if (blocks.length > firstHtmlBlock && isNonEmptyParagraph(blocks.at(-1)) && node.next?.type === 'paragraph') {
      blocks.push(paragraph.create());
    }
  };
};

const normalizeHtmlBlocks = ({ instance }) => {
  let preservesParagraphBreaks = false;
  return {
    markdownParsers: {
      htmlBlock(node) {
        if (!preservesParagraphBreaks) {
          preserveHtmlParagraphBreaks(instance);
          preservesParagraphBreaks = true;
        }
        if (node.literal) {
          const html = node.literal.trimStart();
          // Give unsupported non-element blocks a tag so Toast UI can sanitize and parse the fragment.
          const needsElement = /^<[!?]/.test(html) && !toastUiHtmlComment.test(html);
          node.literal = needsElement ? `<div>${html}</div>` : html;
        }
      },
    },
  };
};

const props = defineProps({
  id: {
    type: String,
    default: 'toastui-editor',
  },
  options: Object,
  initialValue: String,
  initialEditType: {
    type: String,
    default: 'wysiwyg',
  },
  height: {
    type: String,
    default: '300px',
  },
  previewStyle: {
    type: String,
    default: 'tab',
  },
});

const emit = defineEmits(editorEvents);
const eventOptions = {};
editorEvents.forEach((event) => {
  eventOptions[event] = (...args) => {
    emit(event, ...args);
  };
});

const editorContainer = {
  editor: null,
};
onMounted(() => {
  const el = document.querySelector(`#${props.id}`);
  const options = {
    ...props.options,
    plugins: [...(props.options?.plugins ?? []), normalizeHtmlBlocks],
    initialValue: props.initialValue,
    initialEditType: props.initialEditType,
    previewStyle: props.previewStyle,
    height: props.height,
    events: eventOptions,
    el,
  };
  editorContainer.editor = new Editor(options);
});

function invoke(methodName, ...args) {
  let result = null;

  if (editorContainer.editor[methodName]) {
    result = editorContainer.editor[methodName](...args);
  }

  return result;
}

defineExpose({
  invoke,
});
</script>

<template>
  <div>
    <div :id="id"></div>
  </div>
</template>

<style scoped>

</style>
