package io.joshuasalcedo.schema.port.out;

import java.util.List;
import java.util.Optional;
import io.joshuasalcedo.schema.action.Reaction;

/**
 * Outbound port: where reaction definitions are kept. The library ships
 * {@link io.joshuasalcedo.schema.adapter.InMemoryReactionRepository}. Reactions arrive here already checked.
 */
public interface ReactionRepository {

    /** @return every reaction, in the order they were defined */
    List<Reaction> findAll();

    /**
     * @param name the reaction's name
     * @return the reaction, or empty
     */
    Optional<Reaction> find(String name);

    /**
     * Stores a reaction, replacing the one with its name (which keeps its place in the order).
     *
     * @param reaction the reaction
     */
    void save(Reaction reaction);

    /**
     * Removes a reaction; nothing happens if there is none.
     *
     * @param name its name
     */
    void delete(String name);
}
