import { computed, nextTick, ref, type Ref } from 'vue'

/** Inserts or replaces a span in a textarea without touching text outside the caret/selection. */
export function useVoiceInsert(text: Ref<string>, element: Ref<HTMLTextAreaElement | null>) {
  const start = ref(0)
  const end = ref(0)
  const hasSelection = computed(() => end.value > start.value)

  function captureSelection() {
    const field = element.value
    if (!field) return
    start.value = field.selectionStart ?? 0
    end.value = field.selectionEnd ?? start.value
  }

  function insertAtCursor(fragment: string) {
    const value = fragment.trim()
    if (!value) return
    const field = element.value
    const at = field?.selectionStart ?? start.value
    text.value = text.value.slice(0, at) + value + text.value.slice(at)
    const caret = at + value.length
    void nextTick(() => {
      if (!field) return
      field.focus()
      field.setSelectionRange(caret, caret)
      start.value = caret
      end.value = caret
    })
  }

  function replaceSelection(fragment: string) {
    const value = fragment.trim()
    if (!value) return
    const field = element.value
    const liveFrom = field?.selectionStart ?? 0
    const liveTo = field?.selectionEnd ?? 0
    const from = liveTo > liveFrom ? liveFrom : start.value
    const to = liveTo > liveFrom ? liveTo : end.value
    if (to <= from) {
      insertAtCursor(value)
      return
    }
    text.value = text.value.slice(0, from) + value + text.value.slice(to)
    const caret = from + value.length
    void nextTick(() => {
      if (!field) return
      field.focus()
      field.setSelectionRange(caret, caret)
      start.value = caret
      end.value = caret
    })
  }

  return { hasSelection, captureSelection, insertAtCursor, replaceSelection }
}
