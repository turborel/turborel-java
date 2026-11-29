package com.turborel.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.internal.codec.Writer;
import com.turborel.jdbc.internal.session.Scripted;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What close sends of a transaction open, over a connection the test scripts ([DESIGN] D16). */
class ClosingTest {
    /** The kinds of the frames a connection over the replies given wrote as it closed, a transaction open. */
    private static String closing(byte[] rollbackAnswer) throws TurborelException, SQLException {
        JdbcConnection c = new JdbcConnection(
                Scripted.after(List.of(), Scripted.complete(true), rollbackAnswer), "jdbc:turborel://scripted");
        c.session().statements().query("INSERT INTO T VALUES (1)");
        assertTrue(c.session().inTransaction());
        int before = Scripted.written(c.session()).length;
        c.close();
        assertTrue(c.isClosed());
        ByteBuffer b = ByteBuffer.wrap(Scripted.written(c.session())).order(ByteOrder.LITTLE_ENDIAN);
        b.position(before);
        StringBuilder kinds = new StringBuilder();
        while (b.hasRemaining()) {
            kinds.append((char) b.get());
            int length = b.getInt();
            b.position(b.position() + length);
        }
        return kinds.toString();
    }

    /**
     * Verifies: [DESIGN] D16 close, a transaction open, sends ROLLBACK and then Terminate, so the
     * server's SESSION.COMMIT_AT_END commits nothing; a ROLLBACK that fails, the transaction still
     * open, is followed by no Terminate, the connection dropped, which the server rolls back.
     */
    @Test
    void closeRollsBackFirst() throws TurborelException, SQLException {
        assertEquals("QX", closing(Scripted.complete(false)));
        byte[] stillOpen = Scripted.frame(
                'E',
                new Writer()
                        .bits32(-910)
                        .string("TB910")
                        .string("refused")
                        .flag(false)
                        .flag(false)
                        .flag(true));
        assertEquals("Q", closing(stillOpen));
    }
}
