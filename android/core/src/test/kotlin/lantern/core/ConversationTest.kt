package lantern.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationTest {
    @Test
    fun takesTurnsAndSkipsUnansweredQuestions() {
        val earlier = listOf(Exchange("one", "1"), Exchange("lost", ""), Exchange("two", "2"))
        assertEquals(
            listOf(
                Said(true, "one"), Said(false, "1"),
                Said(true, "two"), Said(false, "2"),
                Said(true, "three"),
            ),
            conversation(earlier, "three"),
        )
    }
}
