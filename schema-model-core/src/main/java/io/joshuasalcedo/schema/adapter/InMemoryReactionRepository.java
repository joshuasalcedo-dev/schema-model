package io.joshuasalcedo.schema.adapter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import io.joshuasalcedo.schema.action.Reaction;
import io.joshuasalcedo.schema.port.out.ReactionRepository;

/** Reactions in memory, in the order they were defined. */
public final class InMemoryReactionRepository implements ReactionRepository {

    private final Map<String, Reaction> byName = new LinkedHashMap<>();

    /** An empty repository. */
    public InMemoryReactionRepository() {
    }

    @Override
    public synchronized List<Reaction> findAll() {
        return new ArrayList<>(byName.values());
    }

    @Override
    public synchronized Optional<Reaction> find(String name) {
        return Optional.ofNullable(byName.get(name));
    }

    @Override
    public synchronized void save(Reaction reaction) {
        byName.put(reaction.name(), reaction);
    }

    @Override
    public synchronized void delete(String name) {
        byName.remove(name);
    }
}
