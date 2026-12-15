package ai.id.vasperalabs.litebox

import androidx.lifecycle.ViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ActivityConstructorSafetyTest {
    @Test
    fun activityConstructors_neverResolveViewModelsBeforeOnCreate() {
        val activities = listOf(
            AdminActivity::class.java,
            BrowserActivity::class.java,
            IncognitoActivity::class.java,
            ShareActivity::class.java,
            WidgetConfigActivity::class.java,
            WebActivity::class.java,
        )
        val javapBin = File(System.getProperty("java.home"), "bin/javap")
            .takeIf { it.canExecute() }
            ?.absolutePath
            ?: "javap"
        val invokePattern = Regex("""\binvoke(?:special|virtual|static|interface)\b""")
        val methodCommentPattern = Regex("""//\s+(?:Interface)?Method\s+([^\s:]+):\([^)]*\)(.+)""")
        val forbiddenTargetPattern = Regex("""(?:kotlin/Lazy|androidx/lifecycle/ViewModelLazy)\.getValue$""")

        val tempDir = Files.createTempDirectory("activity-ctor-test")
        val violations = mutableListOf<String>()
        try {
            for (clazz in activities) {
                val resourceName = "${clazz.simpleName}.class"
                val classBytes = clazz.getResourceAsStream(resourceName)?.use { it.readBytes() }
                assertNotNull("Could not locate compiled bytecode resource $resourceName for ${clazz.name}", classBytes)

                val classFile = tempDir.resolve(resourceName)
                Files.write(classFile, classBytes!!)

                val process = ProcessBuilder(
                    javapBin,
                    "-c",
                    "-p",
                    classFile.toAbsolutePath().toString(),
                )
                    .redirectErrorStream(false)
                    .start()
                val stdout = process.inputStream.bufferedReader().readText()
                val stderr = process.errorStream.bufferedReader().readText()
                val exitCode = process.waitFor()
                assertEquals(
                    "javap failed for ${clazz.name}: $stderr",
                    0,
                    exitCode,
                )

                val ctorLines = extractDefaultConstructorLines(stdout, clazz.name)
                assertTrue(
                    "Failed to extract <init>() bytecode section for ${clazz.name}",
                    ctorLines.isNotEmpty(),
                )

                for (line in ctorLines) {
                    if (!invokePattern.containsMatchIn(line)) continue
                    val match = methodCommentPattern.find(line) ?: continue
                    val target = match.groupValues[1]
                    val returnDescriptor = match.groupValues[2].trim()

                    if (target.endsWith("getViewModelStore") || forbiddenTargetPattern.containsMatchIn(target)) {
                        violations += "${clazz.simpleName}.<init>(): forbidden call $target (${line.trim()})"
                        continue
                    }

                    if (returnDescriptor.startsWith("L") && returnDescriptor.endsWith(";")) {
                        val internalName = returnDescriptor.substring(1, returnDescriptor.length - 1)
                        val returnClass = Class.forName(internalName.replace('/', '.'), false, clazz.classLoader)
                        if (ViewModel::class.java.isAssignableFrom(returnClass)) {
                            violations += "${clazz.simpleName}.<init>(): resolves ViewModel via $target -> ${returnClass.name} (${line.trim()})"
                        }
                    }
                }
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }

        assertTrue(
            "Activity constructors must not resolve ViewModels or ViewModelStore before onCreate():\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    private fun extractDefaultConstructorLines(disassembly: String, className: String): List<String> {
        val header = "public $className();"
        val lines = disassembly.lineSequence().toList()
        val startIndex = lines.indexOfFirst { it.trim() == header }
        if (startIndex == -1) return emptyList()

        val result = mutableListOf<String>()
        for (index in (startIndex + 1) until lines.size) {
            val line = lines[index]
            if (line.isBlank() || line.trim() == "}") break
            result += line
        }
        return result
    }
}
