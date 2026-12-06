# Statements and Cursors

[Contents](README.md)

## NAME

`Statements`, `Statement`, `Column`, `Declared`, `Called`, `Outcome`, `Batch`, `Orientation`,
`Sink`, `Streamed`, `Told`, and of `Controls` `queryMany` and `setQueryAttributes`: the
low-level client's statements, as turborel-client gives them

## SYNOPSIS

```java
package com.turborel.jdbc.internal.session;

public final class Statements {                     // Connection.statements()
    public Outcome query(String sql) throws TurborelException;
    public Streamed queryInto(String sql, Sink sink) throws TurborelException;
    public Statement prepare(String sql) throws TurborelException;
    public Outcome execute(Statement statement, List<Value> values) throws TurborelException;
    public Batch openCursor(Statement statement, List<Value> values, long rows) throws TurborelException;
    public Batch openCursor(Cursor cursor, List<Value> values, long rows) throws TurborelException;
    public Batch fetch(Statement statement, long rows) throws TurborelException;
    public Batch fetch(Cursor cursor, long rows) throws TurborelException;
    public Batch openScrollable(Statement statement, List<Value> values, long rows) throws TurborelException;
    public Batch openScrollable(Cursor cursor, List<Value> values, long rows) throws TurborelException;
    public Batch fetch(Statement statement, long rows, Orientation orientation) throws TurborelException;
    public Batch fetch(Cursor cursor, long rows, Orientation orientation) throws TurborelException;
    public void closeCursor(Statement statement) throws TurborelException;
    public void closeCursor(Cursor cursor) throws TurborelException;
    public Statement describe(Statement statement) throws TurborelException;
    public List<Column> describe(Cursor cursor) throws TurborelException;
    public void deallocate(Statement statement) throws TurborelException;
    public record Cursor(Statement statement, long number) {}
}

public record Statement(long number, List<Parameter> parameters, List<Column> columns, Called called) {}

// com.turborel.jdbc.internal.codec
public record Column(@Nullable String name, DataType type, boolean notNull, @Nullable Declared declared) {
    public String typeWritten();
}
public record Declared(String name, String written) {}
public record Orientation(Kind kind, long offset) {     // PRIOR, FIRST, LAST, ABSOLUTE, RELATIVE
    public static final Orientation PRIOR, FIRST, LAST;
    public static Orientation absolute(long j);
    public static Orientation relative(long j);
}
public record Called(TypeName procedure, List<Mark> marks) {
    public record Mark(ParameterMode mode, long ordinal, Parameter parameter) {}
}
public enum ParameterMode { IN, INOUT, OUT }
public sealed interface Outcome {
    record Rows(List<Column> columns, List<List<Value>> rows) implements Outcome {}
    record Done(Completed completed) implements Outcome {}
}
public record Batch(List<List<Value>> rows, boolean more) {}
public interface Sink {
    void columns(List<Column> columns);
    void rows(List<List<Value>> rows);
}
public sealed interface Streamed {
    record Rows(long count) implements Streamed {}
    record Done(Completed completed) implements Streamed {}
}

public final class Told {                           // Connection.told()
    public @Nullable Long commitPosition();
    public @Nullable Long rowsAffected();
    public @Nullable Timing serverTime();
    public List<String> lastGenerated();
    public List<TurborelException> conditions();
    public List<TurborelException> takeConditions();
}

public final class Controls {                       // Connection.controls()
    public Ran queryMany(String sql) throws TurborelException;
    public void setQueryAttributes(List<Attribute> attributes) throws TurborelException;
}
public record Ran(List<Outcome> outcomes, @Nullable TurborelException failure) {}

public final class Connection {
    public void setAutocommit(boolean on);
    public boolean autocommit();
    public boolean inTransaction();
    public @Nullable String warning();
}
```

These packages are not exported by the module (RULES.md D2): JDBC's
classes rest on them ([Statement](03-api-statements.md)).

## DESCRIPTION

**Running.** `query` runs one statement: of a query, its columns and
rows, `Outcome.Rows`; of another, its completion, `Outcome.Done`, its
SQLCODE, 0 or 100, and SQLSTATE. `queryInto` gives a query's columns,
then its rows a batch at a time as they come, to a `Sink`, and gives how
many there were. Each statement ends its transaction under autocommit,
by the request's `ends`.

**Prepared statements.** `prepare` gives a `Statement` of the client's
number, counted from 0: its parameters' types, its inputs alone, in the
order of their `?` marks; and its columns, a query's, or of a CALL one
for each `?` of an OUT or INOUT parameter, in the procedure's order.
Granted `parameter-modes`, which connecting asks for, a CALL's
`called()` tells its procedure's specific name and each `?` in the
order written, OUT ones too: its parameter's mode, `ParameterMode` IN,
INOUT or OUT, its ordinal position from 1 and its type; of another
statement it is none, and each parameter is IN.
`execute` runs it with a value for each parameter: a query's rows, all
of them; a CALL's output parameters' values, as a row; another
statement's completion. `deallocate` destroys it. A statement stays on
the server until it is deallocated or the session ends: a connection
holds at most SERVER.MAX_STATEMENTS, 1024, and refuses the next prepare
with SQLSTATE TB918, so a program that prepares per request deallocates
each as it is done with it. JDBC's statements do so themselves
([Statement](03-api-statements.md)).

**Cursors.** `openCursor` executes a query and takes at most `rows` of
its rows, all if 0; the `Batch` says whether more follow. `fetch` takes
the next, the last batch closing the cursor; `closeCursor` closes it
early. Granted `cursors`, a statement has several cursors open at once,
each a `Cursor` of a number of the program's; 0 is the one a statement
has without it. Under autocommit, granted `fetch-ends`, a cursor's
transaction ends as it does. A transaction's end, whatever ends it,
closes every cursor opened in it, scrollable or not: a `fetch` of it
then fails with 24000, and so does its `closeCursor`; `openCursor` or
`openScrollable` of its statement opens it anew, with no
`closeCursor` before it (Turborel's RULES.md D3680).

**Scrollable cursors** *(extension)*. Granted `scroll`, `openScrollable`
opens a query's cursor scrollable: read-only, its first rows taken as
`openCursor` takes them, and open past its last row until `closeCursor`
or the transaction's end, which under autocommit with `fetch-ends`
comes at its close alone. `fetch` of an `Orientation` moves it first,
`PRIOR`, `FIRST`, `LAST`, `absolute(j)` or `relative(j)`, `j` negative
counting from the last or back, and takes at most `rows` rows from the
row moved to; `fetch` without one moves to the next. A move before the
first row or after the last takes none and leaves the cursor there,
open, and the `Batch` says whether the last move found a row. A failed
fetch leaves the cursor where it was; an `Orientation` of a cursor not
opened scrollable fails with SQLSTATE 42000, the cursor left open.
Without `scroll`, both are refused before anything is sent. JDBC's
`TYPE_SCROLL_INSENSITIVE` result sets scroll this way
([ResultSet and Metadata](04-api-result-sets.md)).

**Declared types.** A column's `type` is what its values' tag says, so
SMALLINT, INTEGER, BIGINT, DECIMAL and NUMERIC are all an exact number
of a precision and scale. Granted `declared-types`, which connecting
asks for, a column of a Prepared or Description also has `declared`,
the type it was declared with: its `name`, as the Information Schema's
DATA_TYPE gives it, INTEGER, DECIMAL or USER-DEFINED of a distinct type,
and its type as SQL `written`, INTEGER, DECIMAL(9,2), a distinct type's
schema and name, or INTEGER ARRAY[3]. `typeWritten` gives the declared
type where it was told, else the type its tag says, so INTEGER is then
NUMERIC(10,0). A parameter has no declared type.

**Describe.** Granted `describe`, `describe` gives a statement's
parameters and columns as they are now, or an open cursor's columns.

**Several statements.** Granted `multi-statement`, `queryMany` runs a
text of several statements as one request, each in order, each ending
its transaction under autocommit, the first that fails stopping the
rest: `Ran` gives each outcome, and the failure that stopped the rest.

**Query attributes.** Granted `query-attributes`,
`setQueryAttributes` sets attributes every later Query and Execute
carries until set again, read in SQL by QUERY_ATTRIBUTE(name);
`traceparent` is the request's trace context.

**What a completion tells.** `Told` gives the last statement's, each as
granted: `rowsAffected` (`row-counts`), the rows changed, or a query's
rows once all were read; `lastGenerated` (`generated-values`), the
identity values an INSERT generated; `conditions` (`conditions`), the
warnings it raised, `takeConditions` taking them; `serverTime`
(`row-counts`), total, queued and locks, in microseconds; and
`commitPosition` (`commit-position`), the last commit's log position,
kept until another comes. `warning` gives the SQLSTATE of a warning the
last statement completed with.

## ERRORS

| SQLCODE | SQLSTATE | When |
|---|---|---|
| | the statement's | The server's failure of the statement, which keeps the connection |
| 100 | 02000 | Not a failure: a query that returned no row completes so |
| | 07001 | `execute`: values not one for each parameter |
| | 24000 | A cursor already open opened, one not open fetched or closed, or a statement of an open cursor replaced or deallocated |
| | 42000 | An `Orientation` of a cursor not opened scrollable, the cursor left open |
| | 26000 | A statement deallocated, or forgotten by a reset |
| -919 | 08006 | A numbered cursor, describe, a scrollable cursor, several statements or attributes not granted, refused before anything is sent, the connection kept; a reply out of its statement's order, which loses the connection |
| -919 | 08006 | Attributes past their bounds, refused before anything is sent, the connection kept |

## EXAMPLES

A query's rows:

```java
Outcome.Rows rows = (Outcome.Rows) conn.statements().query("SELECT ID, NAME, SALARY FROM STAFF ORDER BY ID");
for (Column column : rows.columns()) {
    System.out.println(column.name() + " " + column.typeWritten());
}
for (List<Value> row : rows.rows()) {
    System.out.println(row);
}
```

```
ID INTEGER
NAME CHARACTER VARYING(20)
SALARY DECIMAL(8,2)
[Exact[units=1, scale=0], Text[text=Ada], Exact[units=520000, scale=2]]
[Exact[units=2, scale=0], Text[text=Grace], Exact[units=610050, scale=2]]
```

A cursor, read in parts:

```java
Statement names = statements.prepare("SELECT NAME FROM STAFF ORDER BY ID");
Batch batch = statements.openCursor(names, List.of(), 1);
System.out.println(batch);
while (batch.more()) {
    batch = statements.fetch(names, 1);
    System.out.println(batch);
}
```

```
Batch[rows=[[Text[text=Ada]]], more=true]
Batch[rows=[[Text[text=Grace]]], more=false]
```

A scrollable cursor, moved *(extension)*:

```java
Statement names = statements.prepare("SELECT NAME FROM STAFF ORDER BY ID");
statements.openScrollable(names, List.of(), 0);
System.out.println(statements.fetch(names, 1, Orientation.LAST));
System.out.println(statements.fetch(names, 1, Orientation.PRIOR));
System.out.println(statements.fetch(names, 1, Orientation.relative(5)));
statements.closeCursor(names);
```

```
Batch[rows=[[Text[text=Grace]]], more=true]
Batch[rows=[[Text[text=Ada]]], more=true]
Batch[rows=[], more=false]
```

The User's Guide's chapters [Running Queries](../user/03-queries.md)
and [Prepared Statements](../user/04-prepared-statements.md) have more.

## STANDARD

[PROTOCOL Query 'Q'], [PROTOCOL Prepare 'P'], [PROTOCOL Execute 'E'],
[PROTOCOL Fetch 'F'], [PROTOCOL Close 'C'], [PROTOCOL Deallocate 'D'],
[PROTOCOL Describe 'Y'], [PROTOCOL Prepared 'P'], [PROTOCOL Complete 'K'],
[PROTOCOL Conversations]; [CLIENT Running statements],
[CLIENT Prepared statements], [CLIENT What the server tells],
[CLIENT Controlling the session].

## SEE ALSO

[Connections](21-connections.md),
[Values](23-values.md),
[Errors](30-errors.md)
