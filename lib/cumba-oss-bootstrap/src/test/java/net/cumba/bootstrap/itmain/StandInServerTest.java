package net.cumba.bootstrap.itmain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.EOFException;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import net.cumba.bootstrap.instance.Endpoint;
import net.cumba.bootstrap.instance.WireCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * The stand-in server's own frame bounds: a client that stops sending reads EOF once
 * {@link StandInServer#HELLO_BOUND_MILLIS} (no hello) or {@link StandInServer#OPEN_BOUND_MILLIS}
 * (no OPEN) has passed, instead of both sides blocking for ever - which is what turns a hand-off
 * mutant that drops a client write into a failing test rather than a time-out. The time-outs are
 * generous on purpose (several bounds): no elapsed-time assertion, since a timed bound flakes under
 * load.
 */
class StandInServerTest
{

    private static final long GENEROUS_MILLIS = 5 * StandInServer.OPEN_BOUND_MILLIS;

    @TempDir(factory = ShortTempDir.class)
    Path tmp;

    @Test
    @Timeout(value = GENEROUS_MILLIS, unit = TimeUnit.MILLISECONDS)
    void aClientThatSendsNoHelloReadsEof() throws Exception
    {
        Path instanceDir = tmp.resolve(Endpoint.DIR_NAME);
        try (StandInServer server = new StandInServer(instanceDir, instanceDir,
                n -> StandInServer.Script.accepted());
                SocketChannel client = SocketChannel
                        .open(UnixDomainSocketAddress.of(server.socketPath())))
        {
            assertEquals(-1, client.read(ByteBuffer.allocate(16)),
                    "the server closes a connection that never sends its hello");
            assertTrue(server.hellos().isEmpty(), "no hello was received");
        }
    }


    @Test
    @Timeout(value = GENEROUS_MILLIS, unit = TimeUnit.MILLISECONDS)
    void aClientThatSendsNoOpenReadsEofAfterTheHelloReply() throws Exception
    {
        Path instanceDir = tmp.resolve(Endpoint.DIR_NAME);
        try (StandInServer server = new StandInServer(instanceDir, instanceDir,
                n -> StandInServer.Script.accepted());
                SocketChannel client = SocketChannel
                        .open(UnixDomainSocketAddress.of(server.socketPath())))
        {
            WireCodec.write(client, WireCodec.hello(server.token()));
            String reply = WireCodec.read(client);
            assertTrue(reply.startsWith(WireCodec.PROTOCOL + " "), reply);

            assertThrows(EOFException.class, () -> WireCodec.read(client),
                    "the server closes a connection that never sends its OPEN");
            assertTrue(server.opens().isEmpty(), "no OPEN was received");
        }
    }
}
