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
const nonElementHtmlOpener = String.raw`(?:!--|!\[CDATA\[|\?)`;
const completeNonElementHtml = String.raw`<!--[\s\S]*?-->|<!\[CDATA\[[\s\S]*?\]\]>|<\?[\s\S]*?\?>`;
const unfinishedNonElementHtmlBlock = new RegExp(`^(?!(?:${completeNonElementHtml}))<${nonElementHtmlOpener}`);
const htmlOpenerAfterAngle = String.raw`(?:\/?[a-z]|${nonElementHtmlOpener})`;
const htmlOpener = new RegExp(`<(?=${htmlOpenerAfterAngle})`, 'gi');
const escapeTagText = (text) => text.replace(htmlOpener, '&lt;');

// A closing '>' outside quotes identifies a complete tag even if Toast UI's
// converter doesn't recognize its attributes.
const completeHtmlTag = String.raw`</?[a-z](?:[^<>"']|"[^"]*"|'[^']*')*>`;
const startsWithCompleteHtmlTag = new RegExp(`^${completeHtmlTag}`, 'i');
const markdownMarkup = new RegExp([
  completeNonElementHtml,
  completeHtmlTag,
  String.raw`<[a-z][a-z0-9.+-]{1,31}:[^<>\x00-\x20]*>|<[^<>\s@]+@[a-z0-9.-]+>`,
  String.raw`(?<!\\)\\*<(?=${htmlOpenerAfterAngle})`,
].join('|'), 'gi');

const escapeUnfinishedTags = (text) => text.replace(markdownMarkup, (markup) => {
  if (!markup.endsWith('<')) return markup;

  const backslashes = markup.slice(0, -1);
  // An odd trailing backslash already escapes '<' in Markdown. Don't let it escape '&' instead.
  return backslashes.slice(backslashes.length % 2) + '&lt;';
});

const escapeUnfinishedMarkdownTags = (editor, markdown) => {
  if (!markdown.includes('<')) return markdown;

  const lineOffsets = [0, ...Array.from(markdown.matchAll(/\n/g), (newline) => newline.index + 1)];
  const walker = editor.toastMark.getRootNode().walker();
  let start = 0;
  let result = '';
  // Scan the source between parsed code ranges, regardless of how the other text was parsed.
  for (let event = walker.next(); event; event = walker.next()) {
    const { node } = event;
    if (node.type !== 'code' && node.type !== 'codeBlock') continue;

    const [[startLine, startColumn], [endLine, endColumn]] = node.sourcepos;
    const codeStart = lineOffsets[startLine - 1] + startColumn - 1;
    const codeEnd = lineOffsets[endLine - 1] + endColumn;
    result += escapeUnfinishedTags(markdown.slice(start, codeStart)) + markdown.slice(codeStart, codeEnd);
    start = codeEnd;
  }
  return result + escapeUnfinishedTags(markdown.slice(start));
};

const isParagraph = (node) => node?.type.name === 'paragraph';
const isNonEmptyParagraph = (node) => isParagraph(node) && node.childCount > 0;

let conversionConfigured = false;
const configureHtmlBlockConversion = (editor) => {
  if (conversionConfigured) return;
  conversionConfigured = true;

  const convertors = editor.convertor.toWwConvertors;
  const convertHtmlBlock = convertors.htmlBlock;
  // Toast UI uses an empty paragraph to represent a Markdown paragraph break, but
  // its HTML block converter doesn't insert one between adjacent paragraphs.
  convertors.htmlBlock = (state, node) => {
    const blocks = state.top().content;
    const firstHtmlBlock = blocks.length;
    const paragraph = state.schema.nodes.paragraph;
    const unfinishedBlock = unfinishedNonElementHtmlBlock.test(node.literal);
    if (unfinishedBlock) {
      // Markdown can consume the remaining lines as part of this block. Keep them editable as text.
      for (const line of node.literal.split('\n')) {
        state.addNode(paragraph, null, line ? [state.schema.text(line)] : undefined);
      }
    } else if (isConvertibleHtmlBlock(node.literal)) {
      convertHtmlBlock(state, node);
    } else if (startsWithCompleteHtmlTag.test(node.literal)) {
      // Let Toast UI sanitize and parse the HTML through a tag it recognizes.
      convertHtmlBlock(state, { ...node, literal: `<div>${node.literal}</div>` });
    } else if (node.literal) {
      // An unfinished tag is still a Markdown HTML block. Keep it editable as text.
      state.addNode(paragraph, null, [state.schema.text(node.literal)]);
    }

    // Keep the original line breaks inside a block recovered as literal text.
    const lastParagraphToSeparate = unfinishedBlock ? firstHtmlBlock : blocks.length - 1;
    for (let index = lastParagraphToSeparate; index >= Math.max(firstHtmlBlock, 1); index--) {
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
    const previous = parent?.maybeChild(index - 1);
    const next = parent?.maybeChild(index + 1);
    const inRawHtmlContainer = state.stopNewline && parent?.attrs.rawHTML && ['blockQuote', 'listItem'].includes(parent.type.name);
    if (inRawHtmlContainer && (isParagraph(previous) || isParagraph(next))) {
      // HTML containers suppress Markdown separators. Serialize each paragraph as an HTML element.
      const doc = node.type.schema.topNodeType.create(null, node);
      const { dom } = editor.wwEditor.view.serializeForClipboard(doc.slice(0));
      const paragraph = dom.firstElementChild;
      paragraph.removeAttribute('data-pm-slice');
      state.write(paragraph.outerHTML);
    } else if (!state.stopNewline && parent?.type.name === 'listItem' && node.childCount === 0 &&
        isNonEmptyParagraph(previous) && isNonEmptyParagraph(next)) {
      // A blank Markdown line separates list paragraphs without emitting Toast UI's unindented <br>.
      state.closeBlock(node);
    } else {
      writeParagraph(state, info);
    }
  };
};

const normalizeHtmlBlocks = ({ instance }) => ({
  markdownParsers: {
    htmlBlock(node) {
      configureHtmlBlockConversion(instance);
      if (node.literal) {
        const html = node.literal.trimStart();
        // Give unsupported non-element blocks a tag so Toast UI can sanitize and parse the fragment.
        const needsElement = /^<[!?]/.test(html) && !unfinishedNonElementHtmlBlock.test(html) && !toastUiHtmlComment.test(html);
        node.literal = needsElement ? `<div>${html}</div>` : html;
      }
    },
  },
});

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
  configureHtmlBlockConversion(editor);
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
      result = escapeUnfinishedMarkdownTags(editor, result);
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
