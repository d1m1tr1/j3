package j3.talk;

import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;

/**
 * The bridge between an agent and j3's tools where the system has no {@code nc}: Windows. The agent starts it as the
 * tool server of its session, with the socket of the thread as the one argument. It sends the secret of its environment
 * as the first line, then what the agent writes, and gives the agent what comes back: bytes, never read as text.
 * <p>
 * When the agent ends its side, j3 is told so and ends the connection; when j3 ends it, the bridge is over. The secret
 * is in no message. No Kotlin and nothing of j3: it starts once for each session.
 */
public final class Bridge {
  private static final String SECRET = "J3_TALK_SECRET";

  private Bridge() {}

  public static void main(String[] args) {
    // halt: a thread that waits for the agent's next byte does not keep the bridge.
    Runtime.getRuntime().halt(run(args));
  }

  private static int run(String[] args) {
    String secret = System.getenv(SECRET);
    if (args.length != 1 || secret == null || secret.isEmpty()) {
      System.err.println("j3: this program is started by j3 for an agent.");
      return 2;
    }
    try (SocketChannel socket = SocketChannel.open(UnixDomainSocketAddress.of(args[0]))) {
      write(socket, ByteBuffer.wrap((secret + "\n").getBytes(StandardCharsets.UTF_8)));
      Thread asking = new Thread(() -> ask(socket), "j3-bridge-ask");
      asking.setDaemon(true);
      asking.start();
      FileOutputStream agent = new FileOutputStream(FileDescriptor.out);
      ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
      while (socket.read(buffer) >= 0) {
        agent.write(buffer.array(), 0, buffer.position());
        buffer.clear();
      }
      return 0;
    }
    catch (IOException | RuntimeException e) {
      System.err.println("j3: the tools of j3 are not there (" + e.getClass().getSimpleName() + ").");
      return 1;
    }
  }

  /** What the agent writes goes to j3, until the agent ends its side: j3 is told, and an answer on its way still arrives. */
  private static void ask(SocketChannel socket) {
    try {
      FileInputStream agent = new FileInputStream(FileDescriptor.in);
      byte[] bytes = new byte[64 * 1024];
      int read;
      while ((read = agent.read(bytes)) >= 0) write(socket, ByteBuffer.wrap(bytes, 0, read));
    }
    catch (IOException e) {
      // The agent is gone, or j3 closed the socket: the same as an end.
    }
    try {
      socket.shutdownOutput();
    }
    catch (IOException e) {
      // Closed already.
    }
  }

  private static void write(SocketChannel socket, ByteBuffer bytes) throws IOException {
    while (bytes.hasRemaining()) socket.write(bytes);
  }
}
