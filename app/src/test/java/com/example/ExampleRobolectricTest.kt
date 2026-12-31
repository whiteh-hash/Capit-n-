package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertTrue("Expected non-blank app_name", appName.isNotBlank())
  }

  @Test
  fun `toolSchemas buildOpenRouter includes launch_app without shizuku`() {
    val schemaArr = com.example.tools.ToolSchemas.buildOpenRouterToolsSchema(emptySet())
    val names = (0 until schemaArr.length()).map {
      schemaArr.getJSONObject(it).getJSONObject("function").getString("name")
    }
    assertTrue("Expected open_in_app_window in schema: $names", names.contains("open_in_app_window"))
    assertTrue("Expected launch_app in schema: $names", names.contains("launch_app"))
  }
}
