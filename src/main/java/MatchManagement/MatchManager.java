package MatchManagement;

import Model.CardDefinition;
import Model.CardInstance;
import Model.CardSpecs.*;
import Model.Modifier;
import Model.PlayerInstance;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static Model.CardSpecs.Duration.*;

public class MatchManager {

    private List<PlayerInstance> players;
    private HashMap<Duration, List<Modifier>> modifiers;

    public MatchManager(List<PlayerInstance> players)
    {
        this.players = players;
        this.modifiers = new HashMap<>();
        this.modifiers.put(END_OF_TURN, new ArrayList<>());
        this.modifiers.put(END_OF_ROUND, new ArrayList<>());
        this.modifiers.put(PERMANENT, new ArrayList<>());
        this.modifiers.put(WHILE_ATTACHED, new ArrayList<>());
    }

    public List<PlayerInstance> getPlayers() { return players; }

    // Request target/targets from player input; to be implemented
    public List<Object> requestTargets(EffectSpec effect, CardInstance origin) {
        return null;
    }

    // Request cards from the hand of the target
    public List<CardDefinition> chooseCardsFromHand(PlayerInstance target, EffectSpec effect, CardInstance origin) {
        return null;
    }

    // Request cards from the discard of the target
    public List<CardDefinition> chooseCardsFromDiscard(PlayerInstance target, EffectSpec effect, CardInstance origin) {
        return null;
    }

    public void addModifier(Duration duration, Modifier modifier) {
        if (duration == null) {
            throw new IllegalArgumentException("Modifier duration cannot be null");
        }

        modifiers.get(duration).add(modifier);
        modifier.attach();
    }

    public void removeModifiers(Duration duration) {
        List<Modifier> list = modifiers.get(duration);
        if (list == null) {
            return;
        }
        for (Modifier modifier : list) {
            modifier.detach();
        }
        list.clear();
    }

    public void removeModifier(Duration duration, Modifier modifier) {
        List<Modifier> list = modifiers.get(duration);
        if (list == null || modifier == null) return;
        if (list.remove(modifier)) {
            modifier.detach();
        }
    }
}
