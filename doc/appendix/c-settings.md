# Appendix C: Settings

[Contents](README.md)

## Connection settings

Each connection setting has one name, the same in `Options`, a
connection URI's query and a service file's section; some are also
given by a variable of the environment. They are turborel-client's own,
read as it reads them. [Settings](../user/09-settings.md) tells how the
layers are laid: the program's, then the service's, then the
environment's, then the default.

| Setting | Variable | What it says | Default |
|---|---|---|---|
| `host` | TURBOREL_HOST | The servers, comma-separated: `name`, `name:port`, `[address]`, `[address]:port`, or a path, of a Unix socket or, on Windows, a named pipe | `localhost` |
| `port` | TURBOREL_PORT | The port of each host that carries none: one for all, or one each, comma-separated | 7422 |
| `user` | TURBOREL_USER | The user to connect as | none: it must be given |
| `password` | TURBOREL_PASSWORD | The user's password | the password file's |
| `tls_mode` | TURBOREL_TLS_MODE | `disable`, `prefer`, `require`, `verify-ca` or `verify-full`; a Unix socket or named pipe uses no TLS whatever the mode | `verify-full` |
| `channel_binding` | | `disable`, `prefer` or `require` | `require` for SCRAM over TLS that `verify-ca` or `verify-full` verifies, else `prefer` |
| `application_name` | TURBOREL_APPLICATION_NAME | The program's name, sent as the connection attribute `application` | none |
| `connect_timeout` | TURBOREL_CONNECT_TIMEOUT | Whole seconds each step of connecting waits; 0 for no limit | 30 |
| `service` | TURBOREL_SERVICE | The section of the service file to read | none |
| `service_file` | TURBOREL_SERVICE_FILE | The service file | `.turborel_service.conf` in the home directory |
| `passfile` | TURBOREL_PASSFILE | The password file | `.turborel_pass` in the home directory |
| `target` | | `any`, `read-write` or `read-only` | `any` |
| `load_balance` | | `disable`, the hosts tried in order, or `random` | `disable` |
| `tls_roots` | TURBOREL_TLS_ROOTS | A PEM file of the certificate authorities trusted | none |
| `tls_system_roots` | | `true` to trust the platform's authorities too, else `false` | `false` |
| `tls_certificate` | | A PEM file of the client's certificate chain, to present | none |
| `tls_key` | | A PEM file of its private key | none |
| `server_name` | | The name the server's certificate is checked against | the host's |
| `tls_least_version` | | `1.2` or `1.3`, the least version of TLS taken | `1.3` |
| `tls_key_exchange` | | The key exchange groups offered, by commas, in order, of X25519MLKEM768, SECP256R1MLKEM768, MLKEM768, MLKEM1024, X25519, SECP256R1 and SECP384R1, in any case | `X25519MLKEM768,X25519,SECP256R1,SECP384R1` |
| `database` | TURBOREL_DATABASE | The database, of those the server serves, an identifier *(extension)* | none, the server's default |
| `role` | TURBOREL_ROLE | The role the session sets as it signs in, as SET ROLE of it would *(extension)* | none, the user's default role |
| `range` | TURBOREL_RANGE | The range of a cluster the connection is for, a whole number from 1, sent as Hello's attribute `range`; a node that does not write it sends the connection on to the node that does *(extension)* | none |

A variable set but empty gives nothing. A service's section cannot set
`service` or `service_file`. The words of `tls_mode`, `channel_binding`,
`target`, `load_balance` and `tls_system_roots` are written in lower
case; another is refused (SQLSTATE 08001), as is a version not 1.2 or
1.3, or a list of no group, of a name no group has or of a group twice.
JSSE chooses the groups only from JDK 20, and offers those of the list
it has: on JDK 17 to 19 only the default list is taken, and the JDK
offers its own (RULES.md D18). No setting names a certificate held in
memory ([DataSource](../client/06-api-data-source.md)).

## Pool settings

A pool's settings are the components of `PoolConfig`, each set by its
`with` method over `PoolConfig.defaults()`
([Pools](../client/28-pools.md)).

| `PoolConfig` | turborel-client | What it says | Default |
|---|---|---|---|
| `max` | `max` | The most connections made at once, handed out and idle | 10 |
| `maxIdle` | `max_idle` | The most kept idle | 10 |
| `idleTimeout` | `idle_timeout` | How long one may stay idle; none, as long as it lives | 10 minutes |
| `maxLifetime` | `max_lifetime` | How long one lives from when it was made; none, without limit | 1 hour |
| `maxWait` | `wait` | How long `get` waits for one to come back | 30 seconds |
| `check` | `check` | Whether an idle connection is checked to answer before it is handed out | yes |
| `reset` | `reset` | Statements run as each comes back, after the pool's own | none |
