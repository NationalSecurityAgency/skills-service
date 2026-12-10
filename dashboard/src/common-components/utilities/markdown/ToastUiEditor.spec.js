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
import { afterEach, describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ToastUiEditor from './ToastUiEditor.vue'

describe('Switching HTML blocks to WYSIWYG', () => {
  let wrapper

  const mountEditor = (props = {}) => {
    wrapper = mount(ToastUiEditor, {
      attachTo: document.body,
      props: {
        options: { autofocus: false, usageStatistics: false },
        ...props,
      },
    })
  }

  afterEach(() => {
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
})
