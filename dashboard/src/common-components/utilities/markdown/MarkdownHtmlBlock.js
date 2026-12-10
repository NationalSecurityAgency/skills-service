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
const unfinishedNonElementOpener = (html) => {
  const opener = html.match(startsWithNonElementHtml)?.[0];
  if (!opener) return null;

  const normalizedOpener = opener.toLowerCase();
  return html.includes(nonElementTerminators[normalizedOpener], opener.length) ? null : normalizedOpener;
};

export const normalizeHtmlBlock = (node) => {
  if (node.literal) {
    const html = node.literal.trimStart();
    // Give unsupported non-element blocks a tag so Toast UI can sanitize and parse the fragment.
    const needsElement = /^<[!?]/.test(html) && !unfinishedNonElementOpener(html) && !toastUiHtmlComment.test(html);
    node.literal = needsElement ? `<div>${html}</div>` : html;
  }
};

export const recoverUnfinishedHtmlBlock = (toastMark, literal) => {
  const html = literal.trimStart();
  const opener = unfinishedNonElementOpener(html);
  if (!opener) return null;

  // Suppress every opener whose closing delimiter is absent from this fragment. A nested
  // recovery can only be for a different opener whose delimiter was outside its container,
  // so each character is reparsed at most once per opener type.
  const unfinishedOpeners = new Set([opener]);
  for (const [candidate, terminator] of Object.entries(nonElementTerminators)) {
    if (!html.includes(terminator)) unfinishedOpeners.add(candidate);
  }

  const { constructor: Parser, options } = toastMark.parser;
  const parser = new Parser({
    ...options,
    customParser: { ...options.customParser, htmlBlock: normalizeHtmlBlock },
    frontMatter: false,
  });
  const incorporateLine = parser.incorporateLine;
  const openerAtPosition = new RegExp(`<${nonElementHtmlOpener}`, 'iy');
  const ampersand = '&'.charCodeAt(0);
  parser.incorporateLine = (line) => {
    if (!line.includes('<')) return incorporateLine.call(parser, line);

    // ToastMark uses charCodeAt to peek for a block-start '<', and slice to read
    // the source. Hide unfinished openers only from the peek so code, table cells,
    // and inline Markdown still receive the original text at the original offsets.
    const source = line.replace(/\0/g, '\uFFFD');
    const blockLine = Object(source);
    blockLine.charCodeAt = (index) => {
      if (source[index] !== '<') return source.charCodeAt(index);
      openerAtPosition.lastIndex = index;
      const match = openerAtPosition.exec(source);
      return match && unfinishedOpeners.has(match[0].toLowerCase()) ? ampersand : source.charCodeAt(index);
    };
    return incorporateLine.call(parser, blockLine);
  };
  return parser.parse(html);
};
