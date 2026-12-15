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

import { escapeText } from 'entities/escape'

const unsupportedInlineHtml = /^<(?:\/?pre(?=[\s/>])|[!?])/i
// Match the block openers recognized by Toast UI's WYSIWYG converter.
const htmlTag = /^<(?:[a-z][a-z0-9-]*(?:\s+[a-z_:][a-z0-9:._-]*(?:\s*=\s*(?:[^"'=<>`\x00-\x20]+|'[^']*'|"[^"]*"))?)*\s*\/?|\/[a-z][a-z0-9-]*\s*)>/i
const htmlComment = /^(?:<! ---->|<!--(?:-?[^>-])(?:-?[^-])*-->)/
const htmlParagraphBlockType = 6 // CommonMark block type for tags such as <p>.

export function inlineHtmlEditorPlugin() {
  return {
    markdownParsers: {
      htmlBlock(node, { entering }) {
        if (entering) {
          const html = node.literal.trimStart()
          if (htmlTag.test(html) || htmlComment.test(html)) {
            node.literal = html
            return
          }
          // Toast UI assumes every HTML block begins with a tag or a comment it can parse.
          // Render an unfinished block as text, including any lines the parser grouped into it.
          // Only the parsed block changes; the Markdown editor keeps the original source.
          node.literal = html.split('\n').map((line) => `<p>${escapeText(line)}</p>`).join('')
          node.htmlBlockType = htmlParagraphBlockType
        }
      },
      document(root, { entering }) {
        if (entering) {
          return
        }

        // Walk after inline parsing because Toast UI's inline hooks can miss siblings.
        const walker = root.walker()
        let event
        while ((event = walker.next())) {
          const { node } = event
          if (node.type === 'htmlInline' && unsupportedInlineHtml.test(node.literal)) {
            // The WYSIWYG converter expects a regular tag and assumes a pre token
            // already contains its children. Ignore these tokens in the parsed model;
            // surrounding text and the Markdown source are still available.
            node.type = 'text'
            node.literal = ''
          }
        }
      },
    },
  }
}
