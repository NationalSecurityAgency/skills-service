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
const nonElementHtmlOpener = String.raw`(?:!--|!\[CDATA\[|\?|!(?=[a-z]))`;
const htmlOpenerAfterAngle = String.raw`(?:\/?[a-z]|${nonElementHtmlOpener})`;
const htmlOpener = new RegExp(`<(?=${htmlOpenerAfterAngle})`, 'gi');
const escapeTagText = (text) => text.replace(htmlOpener, '&lt;');

// A closing '>' outside quotes identifies a complete tag even if Toast UI's
// converter doesn't recognize its attributes.
const completeHtmlTag = String.raw`</?[a-z](?:[^<>"']|"[^"]*"|'[^']*')*>`;
const startsWithCompleteHtmlTag = new RegExp(`^${completeHtmlTag}`, 'i');
const nonElementTerminators = {
  '<!--': '-->',
  '<![cdata[': ']]>',
  '<?': '?>',
  '<!': '>',
};
const startsWithNonElementHtml = new RegExp(`^<${nonElementHtmlOpener}`, 'i');
const isUnfinishedNonElementHtmlBlock = (html) => {
  const opener = html.match(startsWithNonElementHtml)?.[0];
  return !!opener && !html.includes(nonElementTerminators[opener.toLowerCase()], opener.length);
};
const markdownNonElementOpener = new RegExp(`<${nonElementHtmlOpener}`, 'iy');
// Match complete tags and autolinks before falling back to a bare '<' and any preceding backslashes.
// Comment, CDATA, and processing-instruction terminators are handled separately to avoid repeated scans.
const markdownMarkup = new RegExp([
  completeHtmlTag,
  String.raw`<[a-z][a-z0-9.+-]{1,31}:[^<>\x00-\x20]*>|<[^<>\s@]+@[a-z0-9.-]+>`,
  String.raw`(?<!\\)\\*<(?=${htmlOpenerAfterAngle})`,
].join('|'), 'gi');

// Escape unfinished markup so literal text survives server-side HTML sanitization.
// The caller passes only Markdown outside parsed code spans and blocks.
const escapeUnfinishedTags = (text) => {
  if (!text.includes('<')) return text;

  const markupMatcher = new RegExp(markdownMarkup);
  const openerMatcher = new RegExp(markdownNonElementOpener);
  const missingTerminators = new Set();
  let start = 0;
  let result = '';
  for (let match = markupMatcher.exec(text); match; match = markupMatcher.exec(text)) {
    const [markup] = match;
    // Complete non-element markup takes precedence over an autolink at the same position.
    openerMatcher.lastIndex = match.index;
    const nonElementOpener = openerMatcher.exec(text);
    if (nonElementOpener) {
      const terminator = nonElementTerminators[nonElementOpener[0].toLowerCase()];
      // A successful search advances past the terminator. A failed search proves that no later
      // opener of this type in the same text segment can close, so only search that suffix once.
      const terminatorIndex = missingTerminators.has(terminator) ? -1 : text.indexOf(terminator, openerMatcher.lastIndex);
      if (terminatorIndex !== -1) {
        markupMatcher.lastIndex = terminatorIndex + terminator.length;
        continue;
      }
      missingTerminators.add(terminator);
    }
    if (markup.endsWith('<')) {
      const backslashes = markup.slice(0, -1);
      // An odd trailing backslash already escapes '<' in Markdown. Don't let it escape '&' instead.
      result += text.slice(start, match.index) + backslashes.slice(backslashes.length % 2) + '&lt;';
      start = markupMatcher.lastIndex;
    }
  }
  return result + text.slice(start);
};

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
const configureEditorConversion = (editor) => {
  if (conversionConfigured || !editor.convertor) return;
  conversionConfigured = true;

  const convertors = editor.convertor.toWwConvertors;
  const paragraphSpacers = new WeakSet();
  const createParagraphSpacer = (paragraph) => {
    const spacer = paragraph.create();
    paragraphSpacers.add(spacer);
    return spacer;
  };
  const convertParagraph = convertors.paragraph;
  convertors.paragraph = (state, node, context) => {
    const blocks = state.top().content;
    const index = blocks.length;
    convertParagraph(state, node, context);
    // On entry, Toast UI inserts an empty paragraph after a preceding Markdown paragraph.
    if (context.entering && node.prev?.type === 'paragraph' && isParagraph(blocks[index])) {
      paragraphSpacers.add(blocks[index]);
    }
  };

  const convertHtmlBlock = convertors.htmlBlock;
  // Toast UI uses an empty paragraph to represent a Markdown paragraph break, but
  // its HTML block converter doesn't insert one between adjacent paragraphs.
  convertors.htmlBlock = (state, node) => {
    const blocks = state.top().content;
    const firstHtmlBlock = blocks.length;
    const paragraph = state.schema.nodes.paragraph;
    const unfinishedBlock = isUnfinishedNonElementHtmlBlock(node.literal);
    if (unfinishedBlock) {
      // ToastMark may have swallowed later Markdown into this block. Escape the opener and
      // reparse the fragment so the remaining lines go through the normal Markdown converters.
      const { toastMark } = editor;
      const markdown = `&lt;${node.literal.slice(1)}`;
      const recovered = new toastMark.constructor(markdown, { ...toastMark.parser.options, frontMatter: false });
      state.convert(recovered.getRootNode());
    } else if (isConvertibleHtmlBlock(node.literal)) {
      convertHtmlBlock(state, node);
    } else if (startsWithCompleteHtmlTag.test(node.literal)) {
      // Let Toast UI sanitize and parse the HTML through a tag it recognizes.
      convertHtmlBlock(state, { ...node, literal: `<div>${node.literal}</div>` });
    } else if (node.literal) {
      // An unfinished tag is still a Markdown HTML block. Keep it editable as text.
      state.addNode(paragraph, null, [state.schema.text(node.literal)]);
    }

    // Reparsed Markdown already has its own spacing; only separate it from preceding content.
    const lastParagraphToSeparate = unfinishedBlock ? firstHtmlBlock : blocks.length - 1;
    for (let index = lastParagraphToSeparate; index >= Math.max(firstHtmlBlock, 1); index--) {
      if (isNonEmptyParagraph(blocks[index - 1]) && isNonEmptyParagraph(blocks[index])) {
        blocks.splice(index, 0, createParagraphSpacer(paragraph));
      }
    }
    if (blocks.length > firstHtmlBlock && isNonEmptyParagraph(blocks.at(-1)) && node.next?.type === 'paragraph') {
      blocks.push(createParagraphSpacer(paragraph));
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
      if (paragraphSpacers.has(node)) {
        state.closeBlock(node);
      } else {
        // Keep explicit line breaks indented within the list item.
        state.write('<br>\n');
      }
    } else {
      writeParagraph(state, info);
    }
  };
};

const normalizeHtmlBlocks = ({ instance }) => ({
  markdownParsers: {
    document() {
      // The initial WYSIWYG model is converted before the editor emits 'load'.
      configureEditorConversion(instance);
    },
    htmlBlock(node) {
      if (node.literal) {
        const html = node.literal.trimStart();
        // Give unsupported non-element blocks a tag so Toast UI can sanitize and parse the fragment.
        const needsElement = /^<[!?]/.test(html) && !isUnfinishedNonElementHtmlBlock(html) && !toastUiHtmlComment.test(html);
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
  configureEditorConversion(editor);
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
