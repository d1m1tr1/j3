package j3.run;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The guard of a command of the user on Windows, as {@code RUN_GUARD} is in the words of {@code /bin/sh} elsewhere. It
 * holds the folder that was looked at, so that nobody can move it or put another in its place, and asks which folder it
 * is. Another one, a link or none: it says so and ends with {@link #GONE}, and the file of the command is left. Then it
 * takes the command from its file, removes the file, and runs it with {@code cmd} in that folder.
 * <p>
 * The command is neither in the arguments nor in the environment of this program: only in the file. What j3 put aside of
 * the environment is given back to the command.
 */
public final class Guard {
  static final int GONE = 97;
  static final int UNREAD = 98;

  private Guard() {}

  public static void main(String[] args) {
    Runtime.getRuntime().halt(run(System.getenv()));
  }

  private static int run(Map<String, String> env) {
    String folder = env.getOrDefault("J3_RUN_FOLDER", "");
    MemorySegment held = null;
    try {
      held = Folder.hold(folder);
      if (held == null || !Folder.identity(held).equals(env.get("J3_RUN_INODE"))) {
        System.out.println("The folder is gone; nothing was run");
        return GONE;
      }
      String command = take(env.get("J3_RUN_FILE"));
      if (command == null) return UNREAD;
      command = command.strip();
      // A backslash right before the last quote would make that a letter of the command, for who parts the words.
      if (command.endsWith("\\")) command += " ";
      ProcessBuilder start = new ProcessBuilder(cmd(), "/d", "/s", "/c", '"' + command + '"').directory(Path.of(folder).toFile()).inheritIO();
      giveBack(start.environment());
      // Ctrl+C in the terminal goes to the command too: the guard waits for what it says.
      sun.misc.Signal.handle(new sun.misc.Signal("INT"), signal -> {});
      Process process = start.start();
      Folder.release(held);
      held = null;
      return process.waitFor();
    }
    catch (Throwable e) {
      System.err.println("j3: the command could not be run (" + e.getClass().getSimpleName() + ").");
      return UNREAD;
    }
    finally {
      if (held != null) Folder.release(held);
    }
  }

  /** The command, once its file is gone; null when it could not be read or its file stays. */
  private static String take(String name) {
    if (name == null) return null;
    Path file = Path.of(name);
    try {
      String command = Files.readString(file, StandardCharsets.UTF_8);
      Files.delete(file);
      return Files.exists(file, LinkOption.NOFOLLOW_LINKS) ? null : command;
    }
    catch (IOException e) {
      return null;
    }
  }

  /** The command line of this Windows by its whole path: no program of the folder or of PATH answers for it. */
  private static String cmd() {
    String root = System.getenv("SystemRoot");
    return Path.of(root == null ? "C:\\Windows" : root, "System32", "cmd.exe").toString();
  }

  static void giveBack(Map<String, String> env) {
    int count = Integer.parseInt(env.getOrDefault("J3_KEPT_N", "0"));
    env.keySet().removeIf(name -> List.of("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS").contains(name.toUpperCase(Locale.ROOT)));
    for (int i = 1; i <= count; i++) {
      String kept = env.remove("J3_KEPT_" + i);
      int at = kept == null ? -1 : kept.indexOf('=');
      if (at > 0) env.put(kept.substring(0, at), kept.substring(at + 1));
    }
    for (String name : List.of("J3_KEPT_N", "J3_RUN_FOLDER", "J3_RUN_INODE", "J3_RUN_FILE", "J3_RUN_SHELL")) env.remove(name);
  }

  /** A folder of Windows, held: while it is, it is neither moved nor removed, nor is a folder above it. */
  private static final class Folder {
    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup KERNEL = SymbolLookup.libraryLookup("kernel32", Arena.global());
    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;
    private static final java.lang.foreign.AddressLayout PTR = ValueLayout.ADDRESS;

    private static java.lang.invoke.MethodHandle call(String name, FunctionDescriptor what) {
      return LINKER.downcallHandle(KERNEL.find(name).orElseThrow(), what);
    }

    /** To read its attributes and to list it: Windows looks at who shares a folder only for a handle that reads it. */
    private static final int HELD = 0x81;

    /** Opened to be asked only, shared with everything but removal, and never through a link. Null when it cannot be. */
    static MemorySegment hold(String folder) throws Throwable {
      try (Arena arena = Arena.ofConfined()) {
        MemorySegment name = arena.allocateFrom(Path.of(folder).toString(), StandardCharsets.UTF_16LE);
        MemorySegment handle = (MemorySegment)call("CreateFileW", FunctionDescriptor.of(PTR, PTR, INT, INT, PTR, INT, INT, PTR))
          .invokeExact(name, HELD, 3, MemorySegment.NULL, 3, 0x02200000, MemorySegment.NULL);
        return handle.address() == -1L || handle.address() == 0L ? null : handle;
      }
    }

    /** As {@code folderIdentity} of j3 writes it; empty for a link, and for what is no folder. */
    static String identity(MemorySegment handle) throws Throwable {
      java.lang.invoke.MethodHandle ask = call("GetFileInformationByHandleEx", FunctionDescriptor.of(INT, PTR, INT, PTR, INT));
      try (Arena arena = Arena.ofConfined()) {
        MemorySegment info = arena.allocate(24, 8);
        if ((int)ask.invokeExact(handle, 9, info, 8) == 0) return "";
        int attributes = info.get(INT, 0);
        if ((attributes & 0x10) == 0 || (attributes & 0x400) != 0) return "";
        if ((int)ask.invokeExact(handle, 18, info, 24) == 0) return "";
        return Long.toHexString(info.get(ValueLayout.JAVA_LONG, 0)) + ":" + Long.toHexString(info.get(ValueLayout.JAVA_LONG, 8)) + ":" +
               Long.toHexString(info.get(ValueLayout.JAVA_LONG, 16));
      }
    }

    static void release(MemorySegment handle) {
      try {
        int closed = (int)call("CloseHandle", FunctionDescriptor.of(INT, PTR)).invokeExact(handle);
      }
      catch (Throwable e) {
        // The end of this program closes it.
      }
    }
  }
}
