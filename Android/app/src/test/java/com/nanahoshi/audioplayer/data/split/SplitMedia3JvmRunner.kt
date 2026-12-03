package com.nanahoshi.audioplayer.data.split

import org.junit.runners.BlockJUnit4ClassRunner
import java.io.ByteArrayOutputStream
import java.net.URI
import javax.tools.FileObject
import javax.tools.ForwardingJavaFileManager
import javax.tools.JavaFileManager
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardJavaFileManager
import javax.tools.ToolProvider

/** Runs Media3's Java MP4 code with the small Android utility surface exercised by the fixtures. */
class SplitMedia3JvmRunner(testClass: Class<*>) :
    BlockJUnit4ClassRunner(media3TestLoader.loadClass(testClass.name))

private val media3TestLoader: ClassLoader by lazy {
    val utilityClasses = compileAndroidUtilities()
    val parentLoader = SplitMedia3JvmRunner::class.java.classLoader
    object : ClassLoader(parentLoader) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name !in utilityClasses &&
                !name.startsWith("androidx.media3.") &&
                !name.startsWith("com.nanahoshi.audioplayer.data.split.")
            ) return super.loadClass(name, resolve)

            synchronized(this) {
                val loaded = findLoadedClass(name) ?: run {
                    val path = name.replace('.', '/') + ".class"
                    val bytecode = utilityClasses[name] ?: parent.getResourceAsStream(path)?.use { it.readBytes() }
                        ?: throw ClassNotFoundException(name)
                    defineClass(name, bytecode, 0, bytecode.size)
                }
                if (resolve) resolveClass(loaded)
                return loaded
            }
        }
    }
}

private fun compileAndroidUtilities(): Map<String, ByteArray> {
    val compiler = checkNotNull(ToolProvider.getSystemJavaCompiler())
    val sources = mapOf(
        "android.text.TextUtils" to """
            package android.text;
            public final class TextUtils {
                public static boolean isEmpty(CharSequence value) {
                    return value == null || value.length() == 0;
                }
            }
        """.trimIndent(),
        "android.util.Pair" to """
            package android.util;
            public class Pair<F, S> {
                public final F first;
                public final S second;
                public Pair(F first, S second) {
                    this.first = first;
                    this.second = second;
                }
                public static <F, S> Pair<F, S> create(F first, S second) {
                    return new Pair<>(first, second);
                }
            }
        """.trimIndent(),
    )
    val inputs = sources.map { (name, source) ->
        object : SimpleJavaFileObject(javaUri(name, JavaFileObject.Kind.SOURCE), JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors: Boolean): CharSequence = source
        }
    }
    val outputs = mutableMapOf<String, ByteArrayOutputStream>()
    val files = object : ForwardingJavaFileManager<StandardJavaFileManager>(compiler.getStandardFileManager(null, null, null)) {
        override fun getJavaFileForOutput(
            location: JavaFileManager.Location,
            className: String,
            kind: JavaFileObject.Kind,
            sibling: FileObject?,
        ): JavaFileObject = object : SimpleJavaFileObject(javaUri(className, kind), kind) {
            override fun openOutputStream() = ByteArrayOutputStream().also { outputs[className] = it }
        }
    }
    files.use {
        check(compiler.getTask(null, it, null, listOf("--release", "11", "-proc:none"), null, inputs).call())
    }
    return outputs.mapValues { it.value.toByteArray() }
}

private fun javaUri(name: String, kind: JavaFileObject.Kind): URI =
    URI.create("mem:///" + name.replace('.', '/') + kind.extension)
