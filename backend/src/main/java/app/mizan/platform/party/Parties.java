package app.mizan.platform.party;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The parties of the current tenant. Reads join the caller's transaction or open a read-only one. */
public interface Parties {

    Optional<Party> find(UUID id);

    /** The party with this code ({@code SWIFT}, {@code PCB}, ...), unique per tenant. */
    Optional<Party> findByCode(String code);

    /** Parties of one kind ({@code null}: all), by code. */
    List<Party> list(PartyKind kind);
}
