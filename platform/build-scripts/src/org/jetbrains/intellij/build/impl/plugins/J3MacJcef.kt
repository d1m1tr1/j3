// j3: remove this workaround when the bundled Mac library restores its native quit callback.
package org.jetbrains.intellij.build.impl.plugins

import org.jetbrains.intellij.build.io.AddDirEntriesMode
import org.jetbrains.intellij.build.io.PackageIndexBuilder
import org.jetbrains.intellij.build.io.ZipEntryProcessorResult
import org.jetbrains.intellij.build.io.readEntryFromZip
import org.jetbrains.intellij.build.io.readZipFile
import org.jetbrains.intellij.build.io.writeZipUsingTempFile
import org.jetbrains.org.objectweb.asm.ClassReader
import org.jetbrains.org.objectweb.asm.ClassVisitor
import org.jetbrains.org.objectweb.asm.ClassWriter
import org.jetbrains.org.objectweb.asm.Handle
import org.jetbrains.org.objectweb.asm.Label
import org.jetbrains.org.objectweb.asm.Opcodes
import org.jetbrains.org.objectweb.asm.Type
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

private const val APP = "org/cef/CefApp"
private const val HANDLER = "org/cef/handler/CefAppHandler"
private const val RUN = "j3BeforeTerminateOnEdt"

/**
 * libjcef in 263-b16 calls CefApp.handleBeforeTerminate()V, missing in the Java half.
 * Pin both class files, including the field, handler and dispose signatures. A new version
 * must be checked against the native library again before we change anything.
 */
internal fun restoreJ3MacQuit(pluginDir: Path) {
  val jar = pluginDir.resolve("lib/modules/intellij.libraries.jcef.jar")
  check(Files.isRegularFile(jar, LinkOption.NOFOLLOW_LINKS)) { "Missing staged JCEF module: $jar" }
  fun pinnedClass(owner: String, sha256: String): ByteArray {
    val bytes = checkNotNull(readEntryFromZip(jar, "$owner.class")) { "Missing $owner in $jar" }
    check(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)) == sha256) {
      "JCEF changed: recheck the macOS quit callback before packaging $owner"
    }
    return bytes
  }
  pinnedClass(HANDLER, "ea39d5d21fed6b7c0e5f3587d43cd7e3e525fc00d146f55c30e40165bbfe4a86")
  val original = pinnedClass(APP, "ed360aeda8ce5adfe6cc10d6d3077fb3f49c5820e8a1773f32b5216699bb4647")
  val patched = addQuitCallback(original)
  val index = PackageIndexBuilder(AddDirEntriesMode.NONE)
  val names = HashSet<String>()
  val timestamp = Files.getLastModifiedTime(jar)
  writeZipUsingTempFile(jar, index) { writer ->
    readZipFile(jar) { name, data ->
      check(names.add(name)) { "Duplicate entry $name in $jar" }
      val upper = name.uppercase()
      check(!upper.startsWith("META-INF/") || !(upper.startsWith("META-INF/SIG-") ||
        upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC"))) {
        "Refusing to change a signed JCEF jar: $jar"
      }
      index.addFile(name)
      if (name == "$APP.class") writer.uncompressedData(name, patched)
      else writer.uncompressedData(name, data())
      ZipEntryProcessorResult.CONTINUE
    }
  }
  Files.setLastModifiedTime(jar, timestamp)
}

/** Keep the original methods byte-for-byte. Never load JCEF or AWT in the build process. */
private fun addQuitCallback(original: ByteArray): ByteArray {
  val reader = ClassReader(original)
  val writer = ClassWriter(reader, 0)
  reader.accept(object : ClassVisitor(Opcodes.ASM9, writer) {
    override fun visitEnd() {
      // EventQueue.invokeLater(this::j3BeforeTerminateOnEdt)
      with(writer.visitMethod(Opcodes.ACC_PROTECTED or Opcodes.ACC_FINAL, "handleBeforeTerminate", "()V", null, null)) {
        visitCode()
        visitVarInsn(Opcodes.ALOAD, 0)
        val factory = Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/LambdaMetafactory", "metafactory",
                             "(Ljava/lang/invoke/MethodHandles\$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;" +
                             "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)" +
                             "Ljava/lang/invoke/CallSite;", false)
        val voidMethod = Type.getMethodType("()V")
        visitInvokeDynamicInsn("run", "(L$APP;)Ljava/lang/Runnable;", factory, voidMethod,
                               Handle(Opcodes.H_INVOKESTATIC, APP, RUN, "(L$APP;)V", false), voidMethod)
        visitMethodInsn(Opcodes.INVOKESTATIC, "java/awt/EventQueue", "invokeLater", "(Ljava/lang/Runnable;)V", false)
        visitInsn(Opcodes.RETURN)
        visitMaxs(1, 1)
        visitEnd()
      }
      // A true return leaves the exit decision to the IDE, as JBCefApp.MyCefAppHandler expects.
      val flags = Opcodes.ACC_PRIVATE or Opcodes.ACC_STATIC or Opcodes.ACC_SYNTHETIC
      with(writer.visitMethod(flags, RUN, "(L$APP;)V", null, null)) {
        visitCode()
        visitVarInsn(Opcodes.ALOAD, 0)
        visitFieldInsn(Opcodes.GETFIELD, APP, "appHandler_", "L$HANDLER;")
        visitVarInsn(Opcodes.ALOAD, 0)
        visitMethodInsn(Opcodes.INVOKESTATIC, "java/util/Objects", "requireNonNullElse",
                        "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false)
        visitTypeInsn(Opcodes.CHECKCAST, HANDLER)
        visitMethodInsn(Opcodes.INVOKEINTERFACE, HANDLER, "onBeforeTerminate", "()Z", true)
        val done = Label()
        visitJumpInsn(Opcodes.IFNE, done)
        visitVarInsn(Opcodes.ALOAD, 0)
        visitMethodInsn(Opcodes.INVOKEVIRTUAL, APP, "dispose", "()V", false)
        visitLabel(done)
        visitFrame(Opcodes.F_SAME, 0, null, 0, null)
        visitInsn(Opcodes.RETURN)
        visitMaxs(2, 1)
        visitEnd()
      }
      super.visitEnd()
    }
  }, 0)
  return writer.toByteArray()
}
