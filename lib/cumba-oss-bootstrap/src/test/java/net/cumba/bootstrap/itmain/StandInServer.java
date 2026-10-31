package net.cumba.bootstrap.itmain;

import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import net.cumba.bootstrap.instance.Endpoint;
import net.cumba.bootstrap.instance.WireCodec;

/**
 * A test-written v1 server: what the data browser's listener does, reduced to the protocol. Binds a
 * Unix domain socket in a directory, writes the endpoint file as the application does (atomic
 * replace, {@code socket= token= version=}), accepts on a daemon thread and answers each connection
 * by a scripted {@link Script}. The hand-off client is pinned against it from one JVM
 * ({@code HandOffClientTest}) and from five forked ones ({@code MultiProcessHandOffTest}). The
 * socket path must be one a Mac binds too ({@link ShortTempDir#requireBindable}): the tests root
 * their directories with {@link ShortTempDir}.
 */
public final class StandInServer implements AutoCloseable
{

    /** What one connection is answered with. */
    public record Script(String helloReply, List<String> afterOpen, End end)
    {

        /** How the connection ends after the replies. */
        public enum End
        {
            /** Send {@code ACCEPTED}. */
            ACCEPTED,
            /** Send {@code CLOSING}. */
            CLOSING,
            /** Close without a word. */
            EOF,
            /** Never answer (the client's watchdog must act). */
            HANG,
            /** Do not even read the OPEN (a blocked write on the client). */
            NO_READ
        }

        /** The ordinary script: hello back, the replies, then {@code ACCEPTED}. */
        public static Script accepted(String... aReplies)
        {
            return new Script(null, List.of(aReplies), End.ACCEPTED);
        }


        /** Hello back, the replies, then {@code aEnd}. */
        public static Script ending(End aEnd, String... aReplies)
        {
            return new Script(null, List.of(aReplies), aEnd);
        }


        /** {@code DENIED <reason>} instead of the hello back. */
        public static Script denied(String aReason)
        {
            return new Script(WireCodec.DENIED + "\n" + aReason, List.of(), End.EOF);
        }


        /** A hello back of the given text. */
        public static Script hello(String aHelloReply)
        {
            return new Script(aHelloReply, List.of(), End.ACCEPTED);
        }
    }

    /**
     * The receive buffer a {@link Script.End#NO_READ} connection asks for: as small as the system
     * allows, so a client's write blocks early (macOS counts the receiver's buffer; Linux ignores
     * it for a Unix stream socket and blocks on the sender's alone).
     */
    public static final int NO_READ_RCVBUF = 4096;

    /**
     * How long a connection waits for the client's hello before the server closes it, so a client
     * that never sends one reads EOF instead of blocking for ever. Holds for every script,
     * {@link Script.End#NO_READ} and {@link Script.End#HANG} included: only what follows the hello
     * is meant to block. Measured, not chosen (TS-D3): at least 10x the slowest hello wait measured
     * under an 8-busy-loop load, and short enough that a client which loses its hello and retries
     * through its rounds still ends inside the effective Pitest time-out constant (~3000 ms), so
     * the mutant is KILLED by the EOF rather than TIMED_OUT.
     */
    public static final long HELLO_BOUND_MILLIS = 500;

    /**
     * How long a connection waits for the client's OPEN after the hello reply before the server
     * closes it. Measured, not chosen (TS-D3): at least 10x the slowest OPEN wait measured under an
     * 8-busy-loop load (a forked client loads its hand-off classes in between), and below the
     * effective Pitest time-out constant (~3000 ms).
     */
    public static final long OPEN_BOUND_MILLIS = 2_000;

    private final Path instanceDir;

    private final Path socketPath;

    private final String token;

    private final ServerSocketChannel server;

    private final Function<Integer, Script> scripts;

    private final List<List<String>> opens = new CopyOnWriteArrayList<>();

    private final List<String> hellos = new CopyOnWriteArrayList<>();

    private final CountDownLatch hanging = new CountDownLatch(1);

    private volatile boolean hung;

    private final Thread acceptor;

    private final ScheduledThreadPoolExecutor frameTimer;

    private volatile boolean closed;

    private volatile IOException lastError;

    private int connections;

    private final long helloBoundMillis;

    private final long openBoundMillis;

    /**
     * Binds and writes the endpoint, with the in-JVM frame bounds {@link #HELLO_BOUND_MILLIS} and
     * {@link #OPEN_BOUND_MILLIS}.
     *
     * @param aInstanceDir
     *            the instance directory (the endpoint goes there)
     * @param aSocketDir
     *            where the socket is bound (the instance directory, or a fallback directory),
     *            inside a {@link ShortTempDir} directory
     * @throws IllegalArgumentException
     *             for a socket path a Mac would not bind ({@link ShortTempDir#requireBindable})
     * @param aScripts
     *            the script for the n-th connection (0-based)
     */
    public StandInServer(Path aInstanceDir, Path aSocketDir, Function<Integer, Script> aScripts)
        throws IOException
    {
        this(aInstanceDir, aSocketDir, aScripts, HELLO_BOUND_MILLIS, OPEN_BOUND_MILLIS);
    }


    /**
     * Binds and writes the endpoint, with the given frame bounds. A server whose clients are forked
     * JVMs ({@link StandInServerMain}) passes generous ones: between the hello and the OPEN such a
     * client closes its splash and grants the foreground, unmeasured on every platform, and the
     * bound there buys no mutant kill (that test is not run under Pitest), only flake risk.
     *
     * @param aInstanceDir
     *            the instance directory (the endpoint goes there)
     * @param aSocketDir
     *            where the socket is bound (the instance directory, or a fallback directory),
     *            inside a {@link ShortTempDir} directory
     * @throws IllegalArgumentException
     *             for a socket path a Mac would not bind ({@link ShortTempDir#requireBindable})
     * @param aScripts
     *            the script for the n-th connection (0-based)
     * @param aHelloBoundMillis
     *            how long a connection waits for the hello
     * @param aOpenBoundMillis
     *            how long a connection waits for the OPEN after the hello reply
     */
    public StandInServer(Path aInstanceDir, Path aSocketDir, Function<Integer, Script> aScripts,
            long aHelloBoundMillis, long aOpenBoundMillis)
        throws IOException
    {
        helloBoundMillis = aHelloBoundMillis;
        openBoundMillis = aOpenBoundMillis;
        instanceDir = aInstanceDir;
        scripts = aScripts;
        socketPath = ShortTempDir
                .requireBindable(aSocketDir.resolve(Endpoint.SOCKET_PREFIX + hex(16)));
        Files.createDirectories(aSocketDir);
        token = hex(64);
        server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(socketPath));
        writeEndpoint(instanceDir, socketPath, token);
        frameTimer = new ScheduledThreadPoolExecutor(1, r ->
        {
            Thread t = new Thread(r, "stand-in-frame-bound");
            t.setDaemon(true);
            return t;
        });
        frameTimer.setRemoveOnCancelPolicy(true);
        acceptor = new Thread(this::acceptLoop, "stand-in-server");
        acceptor.setDaemon(true);
        acceptor.start();
    }


    /** Writes an endpoint file as the application does: {@code .tmp} + atomic move. */
    public static void writeEndpoint(Path aInstanceDir, Path aSocket, String aToken)
        throws IOException
    {
        Files.createDirectories(aInstanceDir);
        Path tmp = aInstanceDir.resolve(Endpoint.FILE_NAME + ".tmp");
        Files.writeString(tmp,
                Endpoint.KEY_SOCKET + "=" + aSocket + "\n" + Endpoint.KEY_TOKEN + "=" + aToken
                        + "\n" + Endpoint.KEY_VERSION + "=" + WireCodec.VERSION + "\n",
                StandardCharsets.UTF_8);
        Files.move(tmp, aInstanceDir.resolve(Endpoint.FILE_NAME), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
    }


    /** A random hex string. */
    public static String hex(int aChars)
    {
        byte[] bytes = new byte[aChars / 2];
        new java.security.SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes)
        {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }


    /**
     * How many bytes of {@code aText}'s frame this host's socket buffers do NOT take when the
     * receiver never reads, measured on a probe pair set up like a {@link Script.End#NO_READ}
     * connection: written without blocking until the channel takes no more. A blocking write of the
     * frame blocks if and only if this is above zero.
     *
     * @param aDir
     *            where the probe socket is bound (a {@link ShortTempDir} directory)
     * @param aText
     *            the frame's text, as {@link WireCodec#write} sends it
     * @return the bytes left over, 0 when the whole frame fitted
     */
    public static int unwrittenToANonReader(Path aDir, String aText) throws IOException
    {
        byte[] bytes = aText.getBytes(StandardCharsets.UTF_8);
        ByteBuffer frame = ByteBuffer.allocate(4 + bytes.length);
        frame.putInt(bytes.length).put(bytes).flip();
        Path socket = ShortTempDir.requireBindable(aDir.resolve(Endpoint.SOCKET_PREFIX + hex(8)));
        try (ServerSocketChannel probe = ServerSocketChannel.open(StandardProtocolFamily.UNIX))
        {
            probe.bind(UnixDomainSocketAddress.of(socket));
            try (SocketChannel client = SocketChannel.open(UnixDomainSocketAddress.of(socket));
                    SocketChannel accepted = probe.accept())
            {
                accepted.setOption(StandardSocketOptions.SO_RCVBUF, NO_READ_RCVBUF);
                client.configureBlocking(false);
                int written = 1;
                while (frame.hasRemaining() && written > 0)
                {
                    written = client.write(frame);
                }
                return frame.remaining();
            }
        }
        finally
        {
            Files.deleteIfExists(socket);
        }
    }


    public Path socketPath()
    {
        return socketPath;
    }


    public String token()
    {
        return token;
    }


    /** The OPEN path lists received, in order. */
    public List<List<String>> opens()
    {
        return opens;
    }


    /** The tokens of the hellos received. */
    public List<String> hellos()
    {
        return hellos;
    }


    /** The last connection failure seen, for a diagnosis. */
    public IOException lastError()
    {
        return lastError;
    }


    /**
     * Blocks until a connection reached a HANG / NO_READ state.
     *
     * @throws IllegalStateException
     *             if a connection meant to hang ended first (a frame bound closed it, or the client
     *             did): the caller fails at once instead of waiting for ever.
     */
    public void awaitHanging() throws InterruptedException
    {
        hanging.await();
        if (!hung)
        {
            throw new IllegalStateException(
                    "the connection ended before it reached its HANG / NO_READ state: "
                            + lastError);
        }
    }


    // the accepted channel is closed by the connection thread (serve's try-with-resources)
    @SuppressWarnings("PMD.CloseResource")
    private void acceptLoop()
    {
        while (!closed)
        {
            SocketChannel channel;
            try
            {
                channel = server.accept();
            }
            catch (IOException e)
            {
                return;
            }
            int n;
            synchronized (this)
            {
                n = connections++;
            }
            Script script = scripts.apply(n);
            Thread t = new Thread(() -> serve(channel, script), "stand-in-connection-" + n);
            t.setDaemon(true);
            t.start();
        }
    }


    private void serve(SocketChannel aChannel, Script aScript)
    {
        try (aChannel)
        {
            if (aScript.end() == Script.End.NO_READ)
            {
                aChannel.setOption(StandardSocketOptions.SO_RCVBUF, NO_READ_RCVBUF);
            }
            List<String> hello = WireCodec.lines(readBounded(aChannel, helloBoundMillis));
            String got = hello.size() > 1 ? hello.get(1) : "";
            hellos.add(got);
            if (aScript.helloReply() != null)
            {
                WireCodec.write(aChannel, aScript.helloReply());
                if (aScript.helloReply().startsWith(WireCodec.DENIED))
                {
                    return;
                }
            }
            else if (!MessageDigest.isEqual(got.getBytes(StandardCharsets.UTF_8),
                    token.getBytes(StandardCharsets.UTF_8)))
            {
                WireCodec.write(aChannel, WireCodec.DENIED + "\n" + WireCodec.DENIED_TOKEN);
                return;
            }
            else
            {
                WireCodec.write(aChannel, WireCodec.PROTOCOL + " " + WireCodec.VERSION + "\n"
                        + ProcessHandle.current().pid());
            }
            if (aScript.end() == Script.End.NO_READ)
            {
                hung = true;
                hanging.countDown();
                Thread.sleep(Long.MAX_VALUE);
            }
            List<String> open = WireCodec.lines(readBounded(aChannel, openBoundMillis));
            List<String> paths = new ArrayList<>(open.subList(2, open.size()));
            opens.add(paths);
            for (String reply : aScript.afterOpen())
            {
                WireCodec.write(aChannel, reply);
            }
            switch (aScript.end())
            {
            case ACCEPTED -> WireCodec.write(aChannel, WireCodec.ACCEPTED);
            case CLOSING -> WireCodec.write(aChannel, WireCodec.CLOSING);
            case HANG ->
            {
                hung = true;
                hanging.countDown();
                Thread.sleep(Long.MAX_VALUE);
            }
            default ->
            {
                // EOF: just close
            }
            }
        }
        catch (IOException e)
        {
            // the client closed, or the watchdog did: fine for a stand-in, kept for a look
            lastError = e;
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        finally
        {
            if (aScript.end() == Script.End.HANG || aScript.end() == Script.End.NO_READ)
            {
                // a connection meant to hang that ends here never hung: release awaitHanging
                hanging.countDown();
            }
        }
    }


    /**
     * Reads one frame, closing the channel if none arrives within {@code aBoundMillis}: the blocked
     * read then fails, and the client reads EOF.
     */
    private String readBounded(SocketChannel aChannel, long aBoundMillis) throws IOException
    {
        AtomicBoolean settled = new AtomicBoolean();
        ScheduledFuture<?> bound;
        try
        {
            bound = frameTimer.schedule(() ->
            {
                if (settled.compareAndSet(false, true))
                {
                    try
                    {
                        aChannel.close();
                    }
                    catch (IOException e)
                    {
                        lastError = e;
                    }
                }
            }, aBoundMillis, TimeUnit.MILLISECONDS);
        }
        catch (RejectedExecutionException e)
        {
            // close() came first: the connection ends with the server
            throw new IOException("the stand-in server is closed", e);
        }
        try
        {
            return WireCodec.read(aChannel);
        }
        finally
        {
            settled.set(true);
            bound.cancel(false);
        }
    }


    @Override
    public void close() throws IOException
    {
        closed = true;
        frameTimer.shutdownNow();
        server.close();
        acceptor.interrupt();
        Files.deleteIfExists(socketPath);
    }
}
