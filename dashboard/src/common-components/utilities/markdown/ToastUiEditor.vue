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

// Match the tags and comments that Toast UI's HTML block converter accepts.
const toastUiHtmlTag = /^(?:<\/[a-z][a-z0-9-]*\s*>|<[a-z][a-z0-9-]*(?:\s+[a-z_:][a-z0-9:._-]*(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^"'=<>`\x00-\x20]+))?)*\s*\/?>)/i;
const toastUiHtmlComment = /<! ---->|<!--(?:-?[^>-])(?:-?[^-])*-->/;
const isConvertibleHtmlBlock = (html) => toastUiHtmlTag.test(html) || toastUiHtmlComment.test(html);
const escapeTagText = (text) => text.replace(/<(?=\/?[a-z])/gi, '&lt;');

const escapeUnfinishedMarkdownBlocks = (editor, markdown) => {
  if (!markdown.includes('<')) return markdown;

  // Use parsed blocks so saving directly from Markdown doesn't change HTML examples in code fences.
  const lines = markdown.split('\n');
  const walker = editor.toastMark.getRootNode().walker();
  for (let event = walker.next(); event; event = walker.next()) {
    const { node } = event;
    if (node.type !== 'htmlBlock' || !node.literal || isConvertibleHtmlBlock(node.literal)) continue;

    const [[startLine, startColumn], [endLine]] = node.sourcepos;
    for (let line = startLine - 1; line < endLine; line++) {
      const offset = line === startLine - 1 ? startColumn - 1 : 0;
      lines[line] = lines[line].slice(0, offset) + escapeTagText(lines[line].slice(offset));
    }
  }
  return lines.join('\n');
};

const isParagraph = (node) => node?.type.name === 'paragraph';
const isNonEmptyParagraph = (node) => isParagraph(node) && node.childCount > 0;

const configureHtmlBlockConversion = (editor) => {
  const convertors = editor.convertor.toWwConvertors;
  const convertHtmlBlock = convertors.htmlBlock;
  // Toast UI uses an empty paragraph to represent a Markdown paragraph break, but
  // its HTML block converter doesn't insert one between adjacent paragraphs.
  convertors.htmlBlock = (state, node) => {
    const blocks = state.top().content;
    const firstHtmlBlock = blocks.length;
    const paragraph = state.schema.nodes.paragraph;
    if (isConvertibleHtmlBlock(node.literal)) {
      convertHtmlBlock(state, node);
    } else if (node.literal) {
      // An unfinished tag is still a Markdown HTML block. Keep it editable as text.
      state.addNode(paragraph, null, [state.schema.text(node.literal)]);
    }

    for (let index = blocks.length - 1; index >= Math.max(firstHtmlBlock, 1); index--) {
      if (isNonEmptyParagraph(blocks[index - 1]) && isNonEmptyParagraph(blocks[index])) {
        blocks.splice(index, 0, paragraph.create());
      }
    }
    if (blocks.length > firstHtmlBlock && isNonEmptyParagraph(blocks.at(-1)) && node.next?.type === 'paragraph') {
      blocks.push(paragraph.create());
    }
  };

  const markdownConvertors = editor.convertor.toMdConvertors.nodeTypeConvertors;
  const writeParagraph = markdownConvertors.paragraph;
  markdownConvertors.paragraph = (state, info) => {
    const { node, parent, index } = info;
    const inRawHtmlContainer = state.stopNewline && parent?.attrs.rawHTML && ['blockQuote', 'listItem'].includes(parent.type.name);
    if (inRawHtmlContainer && (isParagraph(parent.maybeChild(index - 1)) || isParagraph(parent.maybeChild(index + 1)))) {
      // HTML containers suppress Markdown separators. Serialize each paragraph as an HTML element.
      const doc = node.type.schema.topNodeType.create(null, node);
      const { dom } = editor.wwEditor.view.serializeForClipboard(doc.slice(0));
      const paragraph = dom.firstElementChild;
      paragraph.removeAttribute('data-pm-slice');
      state.write(paragraph.outerHTML);
    } else {
      writeParagraph(state, info);
    }
  };
};

const normalizeHtmlBlocks = ({ instance }) => {
  let conversionConfigured = false;
  return {
    markdownParsers: {
      htmlBlock(node) {
        if (!conversionConfigured) {
          configureHtmlBlockConversion(instance);
          conversionConfigured = true;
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
eventOptions.load = (editor) => {
  const convertors = editor.convertor.toMdConvertors.nodeTypeConvertors;
  const writeText = convertors.text;
  convertors.text = (state, info) => {
    const { node } = info;
    const escaped = escapeTagText(node.text);
    // Markdown escapes alone don't protect literal tags from the server's HTML sanitizer.
    writeText(state, escaped === node.text ? info : { ...info, node: node.type.schema.text(escaped, node.marks) });
  };
  emit('load', editor);
};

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

  const editor = editorContainer.editor;
  if (editor[methodName]) {
    result = editor[methodName](...args);
    if (methodName === 'getMarkdown' && editor.isMarkdownMode()) {
      result = escapeUnfinishedMarkdownBlocks(editor, result);
    }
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
