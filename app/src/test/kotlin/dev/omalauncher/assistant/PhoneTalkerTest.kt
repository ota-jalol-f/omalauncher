package dev.omalauncher.assistant

import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PhoneTalkerTest {
    @Test fun everyToolHasANameADescriptionAndAnObjectOfParameters() {
        for (i in 0 until PhoneTalker.TOOLS.length()) {
            val f = PhoneTalker.TOOLS.getJSONObject(i).getJSONObject("function")
            assertTrue(f.getString("name").isNotBlank())
            assertTrue(f.getString("description").isNotBlank())
            assertTrue(f.getJSONObject("parameters").getString("type") == "object")
        }
        System.getenv("ASSISTANT_PROMPT_OUT")?.let { File(it).writeText(JSONObject().put("system", PhoneTalker.SYSTEM).put("tools", PhoneTalker.TOOLS).toString(2)) }
    }
}
