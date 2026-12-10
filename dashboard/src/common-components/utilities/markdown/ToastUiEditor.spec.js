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
import { afterEach, describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import ToastUiEditor from './ToastUiEditor.vue'

describe('Switching HTML blocks to WYSIWYG', () => {
  let wrapper

  const mountEditor = (props = {}) => {
    let editor
    wrapper = mount(ToastUiEditor, {
      attachTo: document.body,
      props: {
        options: { autofocus: false, usageStatistics: false },
        ...props,
        onLoad: (instance) => { editor = instance },
      },
    })
    return editor
  }

  afterEach(() => {
    vi.restoreAllMocks()
    wrapper?.vm.invoke('destroy')
    wrapper?.unmount()
  })

  it.each([
    ['a declaration', '<!DOCTYPE html>'],
    ['a CDATA section', '<![CDATA[Example]]>'],
    ['a processing instruction', '<?xml version="1.0"?>'],
    ['an empty comment', '<!---->'],
  ])('preserves visible content when a Markdown description contains %s', (_, block) => {
    const description = `First paragraph\n\n${block}<p>Second paragraph</p>`
    mountEditor({ initialEditType: 'markdown' })

    wrapper.vm.invoke('setMarkdown', description, false)
    expect(wrapper.vm.invoke('getMarkdown')).toBe(description)

    wrapper.vm.invoke('changeMode', 'wysiwyg', true)
    const paragraphs = wrapper.findAll('.toastui-editor-ww-container [contenteditable="true"] p')
    expect(paragraphs.map((paragraph) => paragraph.text()).filter(Boolean)).toEqual(['First paragraph', 'Second paragraph'])
  })

  it.each([
    ['HTML comment', '<!-- first line\nsecond line -->'],
    ['CDATA section', '<![CDATA[first line\nsecond line]]>'],
    ['processing instruction', '<?example first line\nsecond line?>'],
  ])('recognizes the closing delimiter on a later line of a %s', (_, block) => {
    const description = `${block}\n\n<p>After the delimiter</p>`
    mountEditor({ initialEditType: 'markdown', initialValue: description })
    expect(wrapper.vm.invoke('getMarkdown')).toBe(description)

    wrapper.vm.invoke('changeMode', 'wysiwyg', true)
    const paragraphs = wrapper.findAll('.toastui-editor-ww-container [contenteditable="true"] p')
    expect(paragraphs.map((paragraph) => paragraph.text()).filter(Boolean)).toEqual(['After the delimiter'])
  })

  it.each([
    ['HTML declaration', '<!DOCTYPE html'],
    ['HTML comment', '<!-- unfinished'],
    ['CDATA section', '<![CDATA[unfinished'],
    ['processing instruction', '<?example unfinished'],
  ])('keeps the rest of the description when switching modes with unfinished %s', (_, block) => {
    const initialValue = `Before\n\n${block}\n\nAfter\n\nLast paragraph`
    const escapedMarkdown = `Before\n\n&lt;${block.slice(1)}\n\nAfter\n\nLast paragraph`
    mountEditor({ initialEditType: 'markdown', initialValue })
    expect(wrapper.vm.invoke('getMarkdown')).toBe(escapedMarkdown)

    wrapper.vm.invoke('changeMode', 'wysiwyg', true)
    const paragraphs = wrapper.findAll('.toastui-editor-ww-container [contenteditable="true"] p')
    const expectedText = ['Before', block, 'After', 'Last paragraph']
    expect(paragraphs.map((paragraph) => paragraph.text()).filter(Boolean)).toEqual(expectedText)
    expect(wrapper.vm.invoke('getMarkdown')).toBe(escapedMarkdown)

    wrapper.vm.invoke('changeMode', 'markdown', true)
    const preview = wrapper.findAll('.toastui-editor-md-preview p')
    expect(preview.map((paragraph) => paragraph.text())).toEqual(expectedText)
  })

  it('keeps Markdown formatting after an unfinished comment through a mode switch', () => {
    const followingMarkdown = '**After**\n\n## Heading\n\n[Link](https://example.com)\n\n* List item'
    const initialValue = `<!-- unfinished\n\n${followingMarkdown}`
    const expectedMarkdown = `&lt;!-- unfinished\n\n${followingMarkdown}`
    mountEditor({ initialEditType: 'markdown', initialValue })
    expect(wrapper.vm.invoke('getMarkdown')).toBe(expectedMarkdown)

    wrapper.vm.invoke('changeMode', 'wysiwyg', true)
    const wysiwyg = wrapper.get('.toastui-editor-ww-container [contenteditable="true"]')
    expect(wysiwyg.get('p').text()).toBe('<!-- unfinished')
    expect(wysiwyg.get('strong').text()).toBe('After')
    expect(wysiwyg.get('h2').text()).toBe('Heading')
    expect(wysiwyg.get('a').attributes('href')).toBe('https://example.com')
    expect(wysiwyg.get('ul > li').text()).toBe('List item')
    expect(wrapper.vm.invoke('getMarkdown')).toBe(expectedMarkdown)

    wrapper.vm.invoke('changeMode', 'markdown', true)
    expect(wrapper.get('.toastui-editor-md-preview strong').text()).toBe('After')
  })

  it('recovers repeated unfinished openers in one parse while preserving code and later formatting', () => {
    const openers = ['<!-- unfinished', '<![CDATA[unfinished', '<?example unfinished']
    const paragraphs = Array.from({ length: 120 }, (_, index) => `${openers[index % openers.length]} ${index}`)
    const initialValue = [
      ...paragraphs,
      '`<!-- inline code`',
      '```html\n<!-- fenced code\n```',
      '<p>HTML paragraph</p>',
      '## Final heading',
      '* **Formatted list item**',
    ].join('\n\n')
    const editor = mountEditor({ initialEditType: 'markdown', initialValue })
    const parse = vi.spyOn(Object.getPrototypeOf(editor.toastMark.parser), 'parse')

    wrapper.vm.invoke('changeMode', 'wysiwyg', true)

    expect(parse).toHaveBeenCalledTimes(1)
    const wysiwyg = wrapper.get('.toastui-editor-ww-container [contenteditable="true"]')
    expect(wysiwyg.findAll(':scope > p').map((paragraph) => paragraph.text()).filter(Boolean)).toEqual([
      ...paragraphs, '<!-- inline code', 'HTML paragraph',
    ])
    expect(wysiwyg.get('p code').text()).toBe('<!-- inline code')
    expect(wysiwyg.get('pre').text()).toContain('<!-- fenced code')
    expect(wysiwyg.get('h2').text()).toBe('Final heading')
    expect(wysiwyg.get('li strong').text()).toBe('Formatted list item')
  })

  it('recovers Markdown in a list item when the closing delimiter is outside the item', () => {
    mountEditor({
      initialEditType: 'markdown',
      initialValue: '<!-- unfinished\n\n* Item\n\n    <?unfinished\n\n    **Inside the item**\n\nOutside ?>',
    })

    wrapper.vm.invoke('changeMode', 'wysiwyg', true)

    const wysiwyg = wrapper.get('.toastui-editor-ww-container [contenteditable="true"]')
    expect(wysiwyg.findAll('li > p').map((paragraph) => paragraph.text()).filter(Boolean)).toEqual([
      'Item', '<?unfinished', 'Inside the item',
    ])
    expect(wysiwyg.get('li strong').text()).toBe('Inside the item')
    expect(wysiwyg.findAll(':scope > p').at(-1).text()).toBe('Outside ?>')
  })

  it.each([
    ['comment', '<!--', '&lt;!--'],
    ['CDATA', '<![CDATA[', '&lt;![CDATA['],
    ['processing instruction', '<?', '&lt;?'],
  ])('opens a bare %s opener at the end of an existing description in WYSIWYG', (_, opener, escapedOpener) => {
    mountEditor({ initialValue: `Before\n\n${opener}` })
    const wysiwyg = '.toastui-editor-ww-container [contenteditable="true"]'
    expect(wrapper.get(wysiwyg).text()).toContain(opener)
    expect(wrapper.vm.invoke('getMarkdown')).toBe(`Before\n\n${escapedOpener}`)

    wrapper.vm.invoke('changeMode', 'markdown', true)
    wrapper.vm.invoke('changeMode', 'wysiwyg', true)

    expect(wrapper.get(wysiwyg).text()).toContain(opener)
    expect(wrapper.vm.invoke('getMarkdown')).toBe(`Before\n\n${escapedOpener}`)
  })

  it.each([
    ['a comment with two trailing hyphens', '<!-- unfinished--'],
    ['a CDATA section with a single closing bracket', '<![CDATA[unfinished]>'],
    ['a processing instruction with a bare closing angle bracket', '<?example unfinished>'],
  ])('preserves the following lines after %s', (_, block) => {
    const description = `${block}\nContinuation\n\nAfter`
    mountEditor({ initialEditType: 'markdown', initialValue: description })

    wrapper.vm.invoke('changeMode', 'wysiwyg', true)
    const paragraphs = wrapper.findAll('.toastui-editor-ww-container [contenteditable="true"] p')
    expect(paragraphs.map((paragraph) => paragraph.text())).toEqual([block, 'Continuation', '', 'After'])
    expect(wrapper.vm.invoke('getMarkdown')).toBe(`&lt;${description.slice(1)}`)
  })

  it('preserves paragraph breaks when opening and switching a mixed description back to Markdown', () => {
    mountEditor({
      initialValue: 'First paragraph\n\n  <p>Second paragraph</p><p>Third paragraph</p>\n\nFourth paragraph',
    })

    wrapper.vm.invoke('changeMode', 'markdown', true)
    expect(wrapper.vm.invoke('getMarkdown')).toBe('First paragraph\n\nSecond paragraph\n\nThird paragraph\n\nFourth paragraph')
  })

  it.each([
    ['blockquote', 'blockquote', '<blockquote>', '</blockquote>'],
    ['list item', 'li', '<ul><li>', '</li></ul>'],
  ])('keeps separate paragraphs inside an HTML %s after switching modes', (_, tag, open, close) => {
    mountEditor({
      initialEditType: 'markdown',
      initialValue: `  ${open}<p>First &amp; second</p><p><strong>Third</strong></p>${close}`,
    })

    wrapper.vm.invoke('changeMode', 'wysiwyg', true)
    wrapper.vm.invoke('changeMode', 'markdown', true)

    expect(wrapper.vm.invoke('getMarkdown')).not.toContain('data-pm-slice')
    const selector = `.toastui-editor-md-preview ${tag}`
    expect(wrapper.findAll(`${selector} > p`).map((paragraph) => paragraph.text())).toEqual(['First & second', 'Third'])
    expect(wrapper.get(`${selector} > p > strong`).text()).toBe('Third')
  })

  it.each(['*', '1.', '7.'])('preserves paragraph breaks inside a Markdown %s list item without adding line breaks', (marker) => {
    mountEditor({
      initialEditType: 'markdown',
      initialValue: `${marker} First paragraph\n\n    <p>Second paragraph</p><p>Third paragraph</p>\n\n    Fourth paragraph`,
    })

    wrapper.vm.invoke('changeMode', 'wysiwyg', true)
    wrapper.vm.invoke('changeMode', 'markdown', true)

    expect(wrapper.vm.invoke('getMarkdown')).toBe(`${marker} First paragraph\n\n    Second paragraph\n\n    Third paragraph\n\n    Fourth paragraph`)
    const preview = wrapper.get('.toastui-editor-md-preview')
    expect(preview.findAll('li > p').map((paragraph) => paragraph.text())).toEqual([
      'First paragraph', 'Second paragraph', 'Third paragraph', 'Fourth paragraph',
    ])
    if (marker === '7.') {
      expect(preview.get('ol').attributes('start')).toBe('7')
    }
    expect(preview.find('br').exists()).toBe(false)
  })

  it('keeps mixed paragraphs in their nested list item without changing sibling items', () => {
    mountEditor({
      initialEditType: 'markdown',
      initialValue: [
        '* Parent item',
        '    * First nested paragraph',
        '',
        '        <p><strong>Second nested paragraph</strong></p>',
        '',
        '        Third nested paragraph',
        '',
        '    * Nested sibling',
        '',
        '* Top-level sibling',
        '',
        'Outside the list',
      ].join('\n'),
    })

    wrapper.vm.invoke('changeMode', 'wysiwyg', true)
    wrapper.vm.invoke('changeMode', 'markdown', true)

    const preview = wrapper.get('.toastui-editor-md-preview .toastui-editor-contents')
    const nestedItem = 'ul > li:first-child > ul > li:first-child'
    expect(preview.findAll(`${nestedItem} > p`).map((paragraph) => paragraph.text())).toEqual([
      'First nested paragraph', 'Second nested paragraph', 'Third nested paragraph',
    ])
    expect(preview.get(`${nestedItem} strong`).text()).toBe('Second nested paragraph')
    expect(preview.get('ul > li:first-child > ul > li:nth-child(2)').text()).toBe('Nested sibling')
    expect(preview.get(':scope > ul > li:nth-child(2)').text()).toBe('Top-level sibling')
    expect(preview.get(':scope > p').text()).toBe('Outside the list')
    expect(preview.find('br').exists()).toBe(false)
  })

  it('keeps ordinary Markdown list paragraphs separate across repeated mode switches', () => {
    const description = '* First paragraph\n\n    **Second paragraph**\n* Next item'
    mountEditor({ initialEditType: 'markdown', initialValue: description })

    for (let roundTrip = 0; roundTrip < 2; roundTrip++) {
      wrapper.vm.invoke('changeMode', 'wysiwyg', true)
      wrapper.vm.invoke('changeMode', 'markdown', true)
      expect(wrapper.vm.invoke('getMarkdown')).toBe(description)
    }

    const preview = wrapper.get('.toastui-editor-md-preview')
    expect(preview.findAll('li:first-child > p').map((paragraph) => paragraph.text())).toEqual([
      'First paragraph', 'Second paragraph',
    ])
    expect(preview.get('li:first-child strong').text()).toBe('Second paragraph')
    expect(preview.get('li:nth-child(2)').text()).toBe('Next item')
    expect(preview.find('br').exists()).toBe(false)
  })

  it.each(['Second paragraph', '<p>Second paragraph</p>'])('keeps an edited list spacer before %s as a paragraph break', (secondParagraph) => {
    const editor = mountEditor({ initialValue: `* First paragraph\n\n    ${secondParagraph}` })
    const view = editor.wwEditor.view
    const wysiwyg = wrapper.get('.toastui-editor-ww-container [contenteditable="true"]')
    const spacer = wysiwyg.findAll('li > p')[1]
    expect(spacer.text()).toBe('')
    const position = view.posAtDOM(spacer.element, 0)
    const temporaryText = 'Temporary text'
    view.dispatch(view.state.tr.insertText(temporaryText, position))
    expect(wysiwyg.findAll('li > p')[1].text()).toBe(temporaryText)
    view.dispatch(view.state.tr.delete(position, position + temporaryText.length))
    expect(wysiwyg.findAll('li > p')[1].text()).toBe('')

    wrapper.vm.invoke('changeMode', 'markdown', true)

    expect(wrapper.vm.invoke('getMarkdown')).toBe('* First paragraph\n\n    Second paragraph')
    const item = wrapper.get('.toastui-editor-md-preview li')
    expect(item.findAll('p').map((paragraph) => paragraph.text())).toEqual(['First paragraph', 'Second paragraph'])
    expect(item.find('br').exists()).toBe(false)
  })

  it.each(['markdown', 'wysiwyg'])('keeps an explicit list line break and paragraph break when opening in %s', (initialEditType) => {
    const initialValue = '* First line\n    <br>\n    Second line\n\n    Separate paragraph'
    mountEditor({ initialEditType, initialValue })

    for (let roundTrip = 0; roundTrip < 2; roundTrip++) {
      wrapper.vm.invoke('changeMode', 'wysiwyg', true)
      expect(wrapper.vm.invoke('getMarkdown')).toBe(initialValue)
      wrapper.vm.invoke('changeMode', 'markdown', true)

      const item = wrapper.get('.toastui-editor-md-preview li')
      const paragraphs = item.findAll('p')
      expect(paragraphs).toHaveLength(2)
      // Toast UI renders the newline before the explicit <br> as a soft break in the preview.
      expect(paragraphs[0].findAll('br')).toHaveLength(2)
      expect(paragraphs[0].text()).toMatch(/First line\s*Second line/)
      expect(paragraphs[1].text()).toBe('Separate paragraph')
    }
  })

  it('serializes an unfinished tag as text without swallowing the following paragraph', () => {
    const initialValue = 'One\n\n  <div\n\nAfter'
    mountEditor({ initialEditType: 'markdown', initialValue })
    expect(wrapper.vm.invoke('getMarkdown')).toBe('One\n\n  &lt;div\n\nAfter')

    wrapper.vm.invoke('changeMode', 'wysiwyg', true)
    const paragraphs = wrapper.findAll('.toastui-editor-ww-container [contenteditable="true"] p')
    expect(paragraphs.map((paragraph) => paragraph.text()).filter(Boolean)).toEqual(['One', '<div', 'After'])
    expect(wrapper.vm.invoke('getMarkdown')).toBe('One\n\n&lt;div\n\nAfter')

    wrapper.vm.invoke('changeMode', 'markdown', true)
    expect(wrapper.vm.invoke('getMarkdown')).toBe('One\n\n&lt;div\n\nAfter')
    const preview = wrapper.findAll('.toastui-editor-md-preview p')
    expect(preview.map((paragraph) => paragraph.text())).toEqual(['One', '<div', 'After'])
  })

  it('keeps a saved escaped tag safe when reopened in WYSIWYG', () => {
    const initialValue = 'One\n\n&lt;div\n\nAfter'
    mountEditor({ initialValue })
    wrapper.vm.invoke('changeMode', 'markdown', true)
    expect(wrapper.vm.invoke('getMarkdown')).toBe(initialValue)
  })

  it.each([
    ['paragraph text', 'One <div\n\nAfter', 'One &lt;div\n\nAfter'],
    ['an HTML block', '<p>One</p>\n <div\n\nAfter', '<p>One</p>\n &lt;div\n\nAfter'],
    ['Markdown-escaped text', 'One \\<div\n\nAfter', 'One &lt;div\n\nAfter'],
    ['an unfinished attribute value', 'One <div title="a > b\n\nAfter', 'One &lt;div title="a > b\n\nAfter'],
  ])('escapes an unfinished tag in %s before saving Markdown', (_, initialValue, expectedMarkdown) => {
    mountEditor({ initialEditType: 'markdown', initialValue })
    expect(wrapper.vm.invoke('getMarkdown')).toBe(expectedMarkdown)
  })

  const htmlWithUnfamiliarAttribute = '<p data-π="example" title="a > b">One</p>'

  it('preserves complete tags with unfamiliar attributes when saving Markdown', () => {
    const initialValue = `${htmlWithUnfamiliarAttribute}\n <div\n\nAfter`
    mountEditor({ initialEditType: 'markdown', initialValue })
    expect(wrapper.vm.invoke('getMarkdown')).toBe(`${htmlWithUnfamiliarAttribute}\n &lt;div\n\nAfter`)
  })

  it('keeps HTML with unfamiliar attributes as a paragraph through a mode switch', () => {
    mountEditor({ initialEditType: 'markdown', initialValue: htmlWithUnfamiliarAttribute })

    wrapper.vm.invoke('changeMode', 'wysiwyg', true)
    expect(wrapper.get('.toastui-editor-ww-container [contenteditable="true"] p').text()).toBe('One')

    wrapper.vm.invoke('changeMode', 'markdown', true)
    expect(wrapper.vm.invoke('getMarkdown')).toBe('One')
    expect(wrapper.get('.toastui-editor-md-preview p').text()).toBe('One')
  })

  it('preserves code examples, complete tags, and autolinks when saving Markdown', () => {
    const before = '<https://example.com> <user@example.com> <span title="<div">example</span> `<div` then '
    const after = '\n\n```html\n<div\n```\n\nAfter'
    mountEditor({ initialEditType: 'markdown', initialValue: `${before}<div${after}` })
    expect(wrapper.vm.invoke('getMarkdown')).toBe(`${before}&lt;div${after}`)
  })

  it.each([
    ['HTML declaration', '<!DOCTYPE html'],
    ['HTML comment', '<!-- unfinished'],
    ['CDATA section', '<![CDATA[unfinished'],
    ['processing instruction', '<?example unfinished'],
  ])('escapes an unfinished %s in prose while preserving it in code examples', (_, block) => {
    const codeExamples = [
      `Inline: \`${block}\``,
      '',
      '```html',
      block,
      '```',
      '',
      `    ${block}`,
      '',
    ].join('\n')
    mountEditor({ initialEditType: 'markdown', initialValue: `${codeExamples}\nProse: ${block}` })

    expect(wrapper.vm.invoke('getMarkdown')).toBe(`${codeExamples}\nProse: &lt;${block.slice(1)}`)
  })
})
