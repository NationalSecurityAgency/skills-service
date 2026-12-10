/*
 * Copyright 2026 SkillTree
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
export const toastUiHtmlComment = /<! ---->|<!--(?:-?[^>-])(?:-?[^-])*-->/;
export const nonElementHtmlOpener = String.raw`(?:!--|!\[CDATA\[|\?|!(?=[a-z]))`;
export const nonElementTerminators = {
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

export const normalizeHtmlBlock = (node) => {
  if (node.literal) {
    const html = node.literal.trimStart();
    // Give unsupported non-element blocks a tag so Toast UI can sanitize and parse the fragment.
    const needsElement = /^<[!?]/.test(html) && !isUnfinishedNonElementHtmlBlock(html) && !toastUiHtmlComment.test(html);
    node.literal = needsElement ? `<div>${html}</div>` : html;
  }
};

export const recoverUnfinishedHtmlBlock = (toastMark, literal) => {
  const html = literal.trimStart();
  if (!isUnfinishedNonElementHtmlBlock(html)) return null;

  // ToastMark may have swallowed later Markdown into the block. Escape the opener
  // and reparse with the editor's HTML block normalization, even when called by the viewer.
  const options = toastMark.parser.options;
  const recovered = new toastMark.constructor(`&lt;${html.slice(1)}`, {
    ...options,
    customParser: { ...options.customParser, htmlBlock: normalizeHtmlBlock },
    frontMatter: false,
  });
  return recovered.getRootNode();
};
