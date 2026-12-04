# DataSource

[Contents](README.md)

## NAME

`TurborelDataSource`: a `javax.sql.DataSource` of connections of the
driver

## SYNOPSIS

```java
package com.turborel.jdbc;

public class TurborelDataSource implements javax.sql.DataSource {
    public TurborelDataSource();
    public String getUrl();
    public void setUrl(String url);                  // jdbc:turborel://, unless set
    public void setSetting(String name, String value);
    public void setUser(String user);
    public String getUser();                         // or null
    public void setPassword(String password);
    public void setCredentials(TurborelCredentials held);  // or null
    public Connection getConnection() throws SQLException;
    public Connection getConnection(String username, String password) throws SQLException;
    public void setLoginTimeout(int seconds);
    public int getLoginTimeout();
}

public final class TurborelCredentials {                // (extension)
    public static TurborelCredentials of(KeyStore store, String alias, char[] password) throws SQLException;
    public static TurborelCredentials fromPem(String chain, String key) throws SQLException;
    public static TurborelCredentials fromDer(List<byte[]> chain, byte[] key) throws SQLException;
    public void replace(KeyStore store, String alias, char[] password) throws SQLException;
}
```

## DESCRIPTION

A data source holds a URL, as [Driver](01-api-driver.md) takes one,
and settings beside it, each set by its name as a property is given to
the driver: `setUser` and `setPassword` set `user` and `password`, and
`setSetting` any other, such as `tls_mode` or `target`.
`getConnection` makes a connection of them, as `Driver.connect` does;
given a user and password, of them in place of those set. The login
timeout is the setting `connect_timeout`, in seconds, 0 for none, and 0
unless set, the driver's default then applying. A data source is a
bean, so a container or a tool may make one by its class's name and
set it by its properties. It logs nothing: a log writer set is kept,
and never written to, and `getParentLogger` fails. It makes each
connection anew; [Pools](28-pools.md) tells of the driver's pool.

**A certificate held in memory** *(extension)*. `setCredentials`
presents a client certificate chain and key held in memory, in place of
the files of `tls_certificate` and `tls_key`, proving the user by the
mechanism `certificate`; no URL or setting names one, as each is text a
program may log (RULES.md D17). `TurborelCredentials` reads them from a
key store's entry, as the platform's keychain or a PKCS #12 file loaded
into memory gives one, or from PEM or DER, the key PKCS #8, PKCS #1 or
SEC 1, and checks the key is the first certificate's. `replace` puts a
renewed one in place for the connections made after; those made go on
with theirs. No `toString` shows the key.

## ERRORS

| SQLCODE | SQLSTATE | When |
|---|---|---|
| -910 | TB910 | A URL that does not begin `jdbc:turborel:` |
| -919 | 08001 | Credentials of no certificate, of a key that cannot be read, or of a key not the certificate's; an alias of no key entry |
| | | As [Driver](01-api-driver.md) says of `connect` |
| -900 | 0A000 | `getParentLogger`, a `SQLFeatureNotSupportedException` |

## EXAMPLES

```java
TurborelDataSource source = new TurborelDataSource();
source.setUrl("jdbc:turborel://127.0.0.1:17434/");
source.setSetting("tls_mode", "verify-full");
source.setSetting("tls_roots", "ca.pem");
source.setSetting("server_name", "localhost");
source.setUser("ann");
source.setPassword("ann's");
source.setLoginTimeout(5);
try (Connection conn = source.getConnection()) {
    System.out.println(conn.getMetaData().getUserName() + " " + source.getLoginTimeout());
}
```

```
ANN 5
```

## STANDARD

[DESIGN] D2; JDBC 4.3, `javax.sql.DataSource`.

## SEE ALSO

[Driver](01-api-driver.md), [Pools](28-pools.md)
