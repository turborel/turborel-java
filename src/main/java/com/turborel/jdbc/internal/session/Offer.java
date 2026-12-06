package com.turborel.jdbc.internal.session;

import com.turborel.jdbc.internal.codec.Attribute;
import com.turborel.jdbc.internal.codec.Compression;
import com.turborel.jdbc.internal.codec.Offered;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What a connection asks for as it opens ([CLIENT What a connection asks for]): the capabilities,
 * the connection's attributes, the shortest request sent compressed once compression is granted,
 * and the database and role Hello names, if any.
 *
 * @param capabilities the capabilities asked for, by name
 * @param attributes the connection's attributes, which the server shows in
 *     INFORMATION_SCHEMA.CONNECTION_ATTRIBUTES
 * @param compressFrom the shortest request sent compressed, once compression is granted
 * @param database the database the connection is of, Hello's tag 21, or none for the server's
 *     default
 * @param role the role the session sets as it begins, Hello's tag 22, or none for the user's
 *     default
 */
public record Offer(
        List<String> capabilities,
        List<Attribute> attributes,
        int compressFrom,
        @Nullable String database,
        @Nullable String role)
        implements Offered {
    /** The connection attribute that names the program. */
    public static final String APPLICATION = "application";

    /**
     * An offer of the parts given.
     *
     * @param capabilities the capabilities, copied
     * @param attributes the attributes, copied
     * @param compressFrom the compression threshold
     * @param database the database, or none
     * @param role the role, or none
     */
    public Offer {
        capabilities = List.copyOf(capabilities);
        attributes = List.copyOf(attributes);
    }

    /**
     * Every capability but compression, which costs time where the network is fast; no
     * attributes.
     *
     * @return the default offer
     */
    public static Offer standard() {
        List<String> all = new ArrayList<>(Capability.ALL);
        all.remove(Capability.COMPRESSION);
        return new Offer(all, List.of(), Compression.DEFAULT_THRESHOLD);
    }

    /**
     * No capability: the protocol's first form, byte for byte.
     *
     * @return an offer of none
     */
    public static Offer none() {
        return new Offer(List.of(), List.of(), Compression.DEFAULT_THRESHOLD);
    }

    /**
     * As it is, asking for compression too.
     *
     * @return the offer with compression
     */
    public Offer compressed() {
        if (capabilities.contains(Capability.COMPRESSION)) {
            return this;
        }
        List<String> more = new ArrayList<>(capabilities);
        more.add(Capability.COMPRESSION);
        return new Offer(more, attributes, compressFrom, database, role);
    }

    /**
     * An offer of the server's default database and the user's default role.
     *
     * @param capabilities the capabilities
     * @param attributes the attributes
     * @param compressFrom the compression threshold
     */
    public Offer(List<String> capabilities, List<Attribute> attributes, int compressFrom) {
        this(capabilities, attributes, compressFrom, null, null);
    }

    /**
     * As it is, of the database named, as Hello's tag 21 names it.
     *
     * @param name the database, or none for the server's default
     * @return the offer naming it
     */
    public Offer database(@Nullable String name) {
        return new Offer(capabilities, attributes, compressFrom, name, role);
    }

    /**
     * As it is, setting the role named as the session begins, as Hello's tag 22 names it.
     *
     * @param name the role, or none for the user's default
     * @return the offer naming it
     */
    public Offer role(@Nullable String name) {
        return new Offer(capabilities, attributes, compressFrom, database, name);
    }

    /**
     * As it is, naming the range {@code range} of a cluster, Hello's attribute {@code range}, in
     * place of any attribute of that name, and asking for the capability {@code range} if it did
     * not (Turborel's RULES.md D3610).
     *
     * @param range the range, a whole number from 1, unsigned
     * @return the offer naming it
     */
    public Offer range(long range) {
        List<String> asked = new ArrayList<>(capabilities);
        if (!asked.contains(Capability.RANGE)) {
            asked.add(Capability.RANGE);
        }
        List<Attribute> kept = new ArrayList<>(attributes);
        kept.removeIf(each -> each.name().equals(Capability.RANGE));
        kept.add(new Attribute(Capability.RANGE, Long.toUnsignedString(range)));
        return new Offer(asked, kept, compressFrom, database, role);
    }

    /**
     * As it is, with a connection attribute.
     *
     * @param name its name
     * @param value its value
     * @return the offer with it
     */
    public Offer attribute(String name, String value) {
        List<Attribute> more = new ArrayList<>(attributes);
        more.add(new Attribute(name, value));
        return new Offer(capabilities, more, compressFrom, database, role);
    }
}
