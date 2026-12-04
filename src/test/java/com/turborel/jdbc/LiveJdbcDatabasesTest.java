package com.turborel.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.internal.settings.Options;
import com.turborel.jdbc.internal.settings.Settings;
import com.turborel.jdbc.testing.LiveServer;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Several databases of one server, each named as a connection opens ([CLIENT The connection URI]). */
@EnabledIfEnvironmentVariable(named = LiveServer.VARIABLE, matches = ".+")
class LiveJdbcDatabasesTest {
    private static final String AT = "jdbc:turborel://" + LiveServer.HOST + ":" + LiveServer.PORT;

    private static final String PLAIN = "/?tls_mode=disable";

    /** Runs a statement, under autocommit, the schema of ANN made first if it is not. */
    private static void run(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement()) {
            try {
                s.execute("CREATE SCHEMA AUTHORIZATION ANN");
            } catch (SQLException made) {
                // Made by another test of the run.
            }
            s.execute(sql);
        }
    }

    /** Whether the connection's database has the table named. */
    private static boolean has(Connection c, String table) throws SQLException {
        try (Statement s = c.createStatement();
                ResultSet rs = s.executeQuery(
                        "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME = '" + table + "'")) {
            assertTrue(rs.next());
            return rs.getInt(1) > 0;
        }
    }

    /**
     * Verifies: [CLIENT The connection URI] a URL's path names the database the connection is of,
     * of those the server serves, read as an identifier, so {@code /sales} is SALES; the setting
     * {@code database} names it too, and none is the server's default; a table made in one database
     * is not of the other, and a connection of the default again sees its own ([PROTOCOL Hello 'H']).
     */
    @Test
    void thePathAndTheSettingNameTheDatabase() throws SQLException, IOException {
        LiveServer.get();
        try (Connection second = DriverManager.getConnection(AT + "/sales?tls_mode=disable", "ann", null)) {
            run(second, "CREATE TABLE IN_SALES (ID INTEGER)");
            assertTrue(has(second, "IN_SALES"));
        }
        try (Connection first = DriverManager.getConnection(AT + PLAIN, "ann", null)) {
            assertTrue(!has(first, "IN_SALES"), "a table of SALES is not of the default");
            run(first, "CREATE TABLE IN_FIRST (ID INTEGER)");
            SQLException none = assertThrows(SQLException.class, () -> run(first, "SELECT * FROM IN_SALES"));
            assertEquals("42000", none.getSQLState(), none.getMessage());
        }
        Properties named = new Properties();
        named.setProperty("user", "ann");
        named.setProperty("database", LiveServer.SECOND);
        try (Connection again = DriverManager.getConnection(AT + PLAIN, named)) {
            assertTrue(has(again, "IN_SALES"), "the setting names SALES");
            assertTrue(!has(again, "IN_FIRST"), "a table of the default is not of SALES");
        }
        try (Connection back = DriverManager.getConnection(AT + PLAIN, "ann", null)) {
            assertTrue(has(back, "IN_FIRST"), "the default again");
        }
    }

    /**
     * Verifies: [CLIENT Where settings come from] TURBOREL_DATABASE names the database, under a
     * database the program names.
     */
    @Test
    void theEnvironmentNamesTheDatabase() throws SQLException, IOException {
        LiveServer.get();
        String uri = "turborel://ann@" + LiveServer.HOST + ":" + LiveServer.PORT + PLAIN;
        Settings fromEnvironment =
                Settings.resolveIn(Options.fromUri(uri), name -> "TURBOREL_DATABASE".equals(name) ? "sales" : null);
        try (com.turborel.jdbc.internal.session.Connection c = fromEnvironment.connect()) {
            c.setAutocommit(true);
            c.statements().query("CREATE TABLE BY_ENVIRONMENT (ID INTEGER)");
        }
        try (Connection second = DriverManager.getConnection(AT + "/sales?tls_mode=disable", "ann", null);
                Connection first = DriverManager.getConnection(AT + PLAIN, "ann", null)) {
            assertTrue(has(second, "BY_ENVIRONMENT"), "made in SALES");
            assertTrue(!has(first, "BY_ENVIRONMENT"), "not of the default");
        }
        Settings overridden = Settings.resolveIn(
                Options.fromUri(
                        "turborel://ann@" + LiveServer.HOST + ":" + LiveServer.PORT + "/sales" + PLAIN.substring(1)),
                name -> "TURBOREL_DATABASE".equals(name) ? "nowhere" : null);
        try (com.turborel.jdbc.internal.session.Connection c = overridden.connect()) {
            assertEquals("ANN", c.authorization(), "the program's database over the environment's");
        }
    }
}
