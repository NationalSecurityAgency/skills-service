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

const unsupportedInlineHtml = /^<(?:\/?pre(?=[\s/>])|[!?])/i

export function inlineHtmlEditorPlugin() {
  return {
    markdownParsers: {
      htmlBlock(node, { entering }) {
        if (entering) {
          // The WYSIWYG converter expects the tag at the start of the parsed block.
          // Normalize only the parsed HTML, leaving the Markdown source intact.
          node.literal = node.literal.trimStart()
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
