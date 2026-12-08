# Appendix B: Errors

[Contents](README.md)

Every failure reaches a program as the driver's error,
`TurborelException`, of its SQLCODE and SQLSTATE
([Errors](../client/30-errors.md)). This appendix lists the codes the
driver raises itself, and how it takes those the server sends.

## The codes the driver raises itself

When the driver fails something itself, rather than relaying the
server's Error, it uses the codes of the table every Turborel driver
shares, turborel-client's own wherever it has the case.

| SQLCODE | SQLSTATE | When | The connection |
|---|---|---|---|
| -919 | 08006 | A reply malformed or too long; the stream failing or closing; a wait that runs out, the message saying the server did not answer in time; TLS's handshake failing; a file of certificates or a key unreadable; the server not proving it knows the SCRAM verifier | lost |
| -919 | 08006 | A request of a capability the server did not grant, or attributes past their bounds, refused before anything is sent; a read timeout set on a stream the program opened | kept |
| -919 | 28000 | A password, or SCRAM not in the clear, over plain TCP, refused before connecting; channel binding required where none can be had; a SCRAM message of the server's malformed or out of turn | not made, or lost |
| -910 | TB910 | The program's misuse for which turborel has no case of its own: a cancel key or a UUID's octets not 16, a statement's Describe naming a cursor, a JSON item's scalar of no SQL/JSON scalar's kind | kept |
| -301 | 22003 | A value the protocol cannot carry: a number past its field, a DECFLOAT of more than 34 digits or past its exponents; a JSON number no number of Turborel's holds exactly | kept |
| -301 | 22021 | A string that is not Unicode, holding a lone surrogate | kept |
| -301 | 22009 | A time zone displacement past -12:59 to +14:00 | kept |
| -301 | 22032 | A string that is no JSON text; a JSON item with no JSON text, as a datetime | kept |
| -301 | 22037 | Two members of a JSON object of one key, where keys are to be unique | kept |
| -301 | 2200N | An XML value's text that is not well-formed XML content | kept |
| -916 | TB916 | A JSON value's stored form, given by the program, damaged | kept |
| -916 | TB916 | A reply, its frame whole, holding a value the driver cannot take: a truth byte other than 0 or 1, a length's units neither 0 nor 1, a JSON value damaged, a Complete's condition malformed, a value of tag 18 or 19; its request fails alone, the rest of its replies read past | kept |
| -900 | 0A000 | Past Turborel's limits: a JSON item nested deeper than 128, or a stored form past 256 MiB, given or received; a message longer than a Java array holds; a scale past a `BigDecimal`'s | kept |

## The codes the server sends

The server's failures come as it sends them, their SQLCODE, SQLSTATE,
message, rule, position and diagnostics kept. The driver reads a few
classes itself:

| SQLSTATE | What the driver does |
|---|---|
| class 01 | A warning, not a failure: the statement completes, and `warning()` gives its SQLSTATE |
| 02000 | No data, not a failure: a query that returned no row completes with SQLCODE 100 |
| 01T01 | Reset or ChangeUser rolled back the transaction that was active: a notice, of severity NOTICE |
| class 08 but 08003 | The connection is lost; through JDBC a `SQLNonTransientConnectionException`, but 08004's |
| 08004 | The server rejected the connection for now, as a login while its database is opened again: connect again. Of several servers, the next is tried, and the failure is 08004 if each rejected it so; through JDBC a `SQLTransientConnectionException`, never a refusal of the user's credentials, which is class 28 |
| class 28 | Of SQLCODE -919, the connection lost: a refusal of credentials at login, or of a session whose user was dropped, 28000. A statement's class 28 has another SQLCODE and leaves the connection, as 28T02 of SQLCODE -104, a cluster node's certificate bound to other ranges than the one asked, which a statement on a compute node may meet, and the 28000 of SET SESSION AUTHORIZATION: given whole, never retried (Turborel's RULES.md D3720). Through JDBC a `SQLInvalidAuthorizationSpecException` |
| TB920 | SQLCODE -920: the statement was cancelled; the session goes on |
| TBR01 | SQLCODE -920: a replica had not applied REPLICATION.READ_AFTER's position in time; the session goes on |
| 08T01 | SQLCODE -919: the connection refused while the database is held REFUSED, never retried and no next host tried; the connection is lost |
| 08007 | SQLCODE -922: a commit in doubt, its outcome unknown; given whole to the program, which decides, never retried nor replayed by the driver, nor retried by its pools; the connection is lost; through JDBC a `SQLNonTransientConnectionException`, not a transient one |
| 08T02 | SQLCODE -919: a login refused while the database is opened again in place, as a replica's node starts, is deposed or takes over, or while a replica's database made anew, or whose log was lost, awaits its group's state; it passes once the database is open or the state is installed, so a round of the hosts refused so is made again after a wait, within the connect timeout; through JDBC a `SQLTransientConnectionException` |
| 08T03 | A node of a cluster that does not write the range the connection names sends it on: its detail is the host and port of the node that does, which is connected to at once, as far as three times in a row, before the next host; of no detail or no port, a refusal like any other (Turborel's RULES.md D3610) |
| 08T05 | A node of a cluster that serves several ranges and has no default range, CLUSTER.DEFAULT_RANGE, refuses a connection that names no range and no database: given as the server told it, its message naming the ranges the node serves, and the next host tried as for any refusal; name a range, or a range's database, `RANGE_n` (Turborel's RULES.md D3619) |
| 53100 | A login refused while the database waits for room under its STORAGE.MAX_BYTES, which lasts until an operator raises the limit or frees files: of several hosts the next is tried, and no later round of the same connecting tries that host again, as 08T02 would; by the SQLSTATE at login alone, a statement's 53100 keeping the connection |
| TBS01, TBR04 | SQLCODE -917: the server is gone, a database whose store a newer opener took, or a member removed from its replica group, serving nothing, reads included, until it is stopped; given whole, the connection lost, nothing sent on it again and no statement retried; of several hosts, every connection of the same settings after passes that server, a pool's too; through JDBC a `SQLNonTransientConnectionException`. Known by the SQLSTATE alone, never by SQLCODE -917, which every class 25 state shares, as a backup's 25000 refusal of a write, whose server is well |
| class 40 | 40000, 40001, 40002: the transaction rolled back; the transaction taken as ended, whatever the Error's active flag says, the connection kept, the transaction never run again on the driver's own; through JDBC a `SQLTransactionRollbackException` |
| TB911 | A conflict with another transaction, the statement undone: the transaction goes on, active, the connection kept, the statement never run again on the driver's own |
| TB918 | A budget spent, a buffer pool with no frame free, a recursion past EXECUTOR.MAX_ITERATIONS, or a user's STATEMENT LIMIT reached: the statement failed, the connection kept, never run again on the driver's own |
| TB910, TB912, TB914, TB915, TB916 | Given whole as the server sent it, never as a connection exception: the connection kept, never retried |
| class 25 | 25000, 25001, 25006, and 25007, a transaction over ranges whose branch on another range would change both definitions and rows: given as the server sent it, the transaction active or not as the Error's active flag says, the connection kept, never retried |
| 0P000 | A role Hello or ChangeUser names that is none or not granted; the connection is lost |
| 01T03 | A Notice before Ready, after Reset or after ChangeUser: the user's default role, granted no more, was passed over; kept as any Notice, a warning through JDBC |
| TBD01 | SQLCODE -910: a request of the routine debugger *(extension)* its target's state does not allow; the session goes on ([Debugger](../client/07-api-debugger.md)) |

Every other code is the statement's failure, and the session goes on.
Turborel's own manual lists the codes its server gives, in its
appendix
[SQLSTATE and SQLCODE](https://github.com/turborel/turborel/blob/main/doc/appendix/a-sqlstate.md).
