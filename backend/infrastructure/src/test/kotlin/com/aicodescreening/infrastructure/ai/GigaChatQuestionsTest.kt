package com.aicodescreening.infrastructure.ai

import com.aicodescreening.application.analysis.AiQuestionDraft
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GigaChatQuestionsTest {
    @Test
    fun readsJsonWithMarkdownOrAnIntroductorySentence() {
        val item = """{"number":1,"text":"Как обрабатывается отмена корутины?"}"""
        val expected = listOf(AiQuestionDraft(1, "Как обрабатывается отмена корутины?"))
        assertEquals(expected, parseGigaChatQuestions("Вот JSON:\n```JSON\n{\"questions\":[$item]}\n```"))
        assertEquals(expected, parseGigaChatQuestions("Вопросы для интервью:\n[$item]"))
        assertEquals(expected, parseGigaChatQuestions("Вот результат: {\"questions\":[$item]}"))
    }

    @Test
    fun readsNumberedQuestionsButRejectsUnstructuredText() {
        assertEquals(
            listOf(
                AiQuestionDraft(1, "Как отменяется корутина?"),
                AiQuestionDraft(2, "Почему здесь используется Flow?")
            ),
            parseGigaChatQuestions("**1.** Как отменяется корутина?\n2) Почему здесь используется Flow?")
        )
        assertNull(parseGigaChatQuestions("Не удалось сформировать вопросы."))
        assertNull(parseGigaChatQuestions("1. Недостаточно данных."))
    }
}
