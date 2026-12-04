package com.turborel.jdbc.internal.codec;

import java.util.List;
import org.jspecify.annotations.Nullable;

/** What a Hello asks for ([PROTOCOL Hello 'H']): its capabilities, attributes, database and role. */
public interface Offered {
    /**
     * The capabilities asked for, by name.
     *
     * @return the capabilities
     */
    List<String> capabilities();

    /**
     * The connection's attributes, tag 1.
     *
     * @return the attributes
     */
    List<Attribute> attributes();

    /**
     * The database the connection is of, tag 21, or none for the server's default.
     *
     * @return the database, or none
     */
    @Nullable
    String database();

    /**
     * The role the session sets as it begins, tag 22, or none for the user's default.
     *
     * @return the role, or none
     */
    @Nullable
    String role();
}
