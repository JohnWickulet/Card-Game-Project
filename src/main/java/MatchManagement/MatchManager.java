package MatchManagement;

import Model.CardInstance;
import Model.CardSpecs.*;
import Model.PlayerInstance;

import java.util.ArrayList;
import java.util.List;

public class MatchManager {

    private List<PlayerInstance> players;

    public MatchManager(List<PlayerInstance> players)
    {
        this.players = players;
    }

    public List<PlayerInstance> getPlayers() { return players; }

    // Request target/targets from player input; to be implemented
    public List<Object> requestTargets(EffectSpec effect, CardInstance origin) {
        return null;
    }
}
